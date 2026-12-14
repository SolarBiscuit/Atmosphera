package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import com.solarbiscuit.atmosphera.lib.world.CloudField;
import net.minecraft.client.multiplayer.ClientLevel;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

import java.nio.ByteBuffer;

/**
 * 0.16.0 "Living sky": the clouds from the synoptic field ({@code docs/Stratos/STRATOS-SYNOPTIC-FIELD.md}). Stratos
 * simulates a coarse 2D field of cloud quantities on the server (128-block cells) and the lib's {@link CloudField}
 * hands the client the two latest windows of it. This pass turns them into two RGBA8 256² targets round the camera at
 * 24 blocks a texel, in the field's drift frame (world position minus the low deck's drift, {@code CloudWeather.lowX}):
 * <ul>
 *   <li>A: coverage (the field's cloud water, bicubic, with the static weather texture's red as detail), type (vertical
 *       development h), stratiform fraction, life envelope (the field's age modulating the static life phase);</li>
 *   <li>B: the wind (steering plus the field's residual) as a direction, its speed, and the instability.</li>
 * </ul>
 * The march reads A in place of the static weather texture under {@code #ifdef ATMOSPHERA_FIELD} (the same number of
 * fetches) and B once per ray. The define is on only while a field is shown, so without Stratos the clouds are exactly
 * those of 0.15.2.
 * <p>
 * Snapshots are uploaded only when one arrives (the {@link CloudField} listener marks them); the targets are redrawn
 * every other frame (every frame while a local field runs). The two snapshots crossfade by the time since the latest
 * arrived: the keyframe interval, or 3 s for a jump. 0.16.7 (AR-4): over 90% of the real time between the last two
 * keyframes (the simulated interval only for the first), with smoothstep easing, so each fade ends before the next
 * keyframe comes even while the field runs faster than real time. Without a keyframe for 15 s (the server stopped sending: there is
 * no "field withdrawn" message) the field fades out over 3 s, as it fades in over 3 s when it first comes.
 * Render thread only, except {@link #onSnapshot}, which runs on the main thread (the same thread on the client).
 */
public final class FieldCompose {
    /** Texels per side of each target. */
    static final int SIZE = 256;
    /** Blocks per texel. */
    static final float TEXEL = 24f;
    /** Blocks the targets cover per side. */
    static final float SPAN = SIZE * TEXEL;
    /** Fade-in and fade-out of the whole field (seconds). */
    private static final float FADE_SECONDS = 3f;
    /** 0.17.2 (AR-10): the crossfade of a jump (a re-seed after a skip of time), slow enough not to pop (was 3 s). */
    private static final float JUMP_FADE_SECONDS = 12f;
    /**
     * No keyframe for this long: the server stopped sending; fade out. 0.17.2 (AR-10): 60 s (was 15: a late keyframe,
     * a server hitch or a save, swapped every cloud for the analytic ones and back, over 3 s each way).
     */
    private static final long STALE_NANOS = 60_000_000_000L;
    /**
     * 0.17.3 (AR-10): the wind target B eases towards each new composite over this long (an exponential with this time
     * constant). The march leans towers downwind, lines up cloud streets and tears fractus by B's wind, once per ray;
     * B followed every gust and each keyframe's residual wind within seconds, so every cloud's coverage lookup slid by
     * up to hundreds of blocks and back: clouds swelled and shrank back every few seconds (measured 2026-12-11: steps
     * of 14 to 26% of the cloudy view between shots 2 s apart; 3% with the per-ray wind taken out).
     */
    private static final float WIND_EASE_SECONDS = 60f;

    private static Program program;
    private static boolean compileFailed;
    private static int fbo;
    private static int targetA;
    private static int targetB;
    /** 0.17.3 (AR-10): the wind drawn the time before (B's history; swapped with {@link #targetB} after each draw). */
    private static int targetBHist;
    /** Whether {@link #targetBHist} holds a composite to ease from, when it was drawn, and its centre (drift frame). */
    private static boolean histValid;
    private static long histNanos;
    /** Snapshot textures: latest A and B, previous A and B. */
    private static final int[] SNAP = new int[4];
    private static final int[] SNAP_SIZE = new int[2];
    private static ByteBuffer upload;

    /** The view the textures hold, and whether a newer one waits for upload. */
    private static CloudField.View shown;
    private static volatile boolean dirty;
    /** The field's weight now (0 off, 1 full), eased in and out. */
    private static float weight;
    /** Whether the cloud programs should be compiled with the field (the define), with hysteresis on the weight. */
    private static boolean wanted;
    private static long lastDrawFrame = -1;
    /** 0.16.1: when the targets were last drawn, and with which coverage gain. */
    private static long lastDrawNanos;
    private static float lastGain = -1f;
    /** 0.16.1: the targets are redrawn at most this often while nothing else changed (20 times a second). */
    private static final long REDRAW_NANOS = 50_000_000L;
    private static long lastKeyframeNanos;
    /**
     * 0.16.7 (AR-4): real seconds between the last two keyframes (0 until two have come in this level), and the
     * simulated seconds between them (0 after a jump).
     */
    private static float keyframeGap;
    private static float keyframeSim;
    private static long lastSimTick = Long.MIN_VALUE;
    /** Where the targets were last drawn: their centre in the drift frame (blocks, a multiple of TEXEL). */
    private static double centreX;
    private static double centreZ;
    /** The valid data's rectangle in the targets (blocks from their centre): min x, min z, max x, max z. */
    private static final float[] RECT = new float[4];
    private static boolean listening;

    private FieldCompose() {
    }

    /** Registers the snapshot listener once (client setup). */
    public static void register() {
        if (!listening) {
            listening = true;
            CloudField.addListener(FieldCompose::onSnapshot);
        }
    }

    private static void onSnapshot(CloudField.Snapshot snapshot) {
        dirty = true;
        if (snapshot != null) {
            long now = System.nanoTime();
            keyframeGap = lastKeyframeNanos != 0L ? (now - lastKeyframeNanos) / 1e9f : 0f;
            keyframeSim = lastSimTick != Long.MIN_VALUE && !snapshot.jump() ? (snapshot.simTick() - lastSimTick) / 20f : 0f;
            lastSimTick = snapshot.simTick();
            lastKeyframeNanos = now;
            CloudWeather.fieldSnapshot(snapshot);
        }
    }

    /**
     * 0.16.7 (AR-4): the real seconds between keyframes while the field runs at least a quarter faster than real time
     * (catching up after the day was sped up or skipped), else 0.
     */
    static float catchUpGap() {
        return keyframeGap > 0.5f && keyframeSim > 1.25f * keyframeGap ? keyframeGap : 0f;
    }

    /** Whether the cloud programs should carry {@code ATMOSPHERA_FIELD} now. */
    static boolean defined() {
        return wanted;
    }

    /** The field's weight now, 0..1. */
    static float weight() {
        return weight;
    }

    /** The field view to render in this level, or null. */
    static CloudField.View current(ClientLevel level) {
        if (!AtmospheraConfig.fieldClouds.get() || !AtmospheraConfig.weather.get()) {
            return null;
        }
        CloudField.View view = CloudField.view();
        if (view == null || !view.latest().dimension().equals(level.dimension())) {
            return null;
        }
        if (System.nanoTime() - lastKeyframeNanos > STALE_NANOS && lastKeyframeNanos != 0L) {
            return null;
        }
        return view;
    }

    /**
     * Eases the weight towards the field being there or not and decides the define. Once per frame before the
     * march, after {@code CloudWeather.update}.
     */
    static void tick(ClientLevel level, float dt) {
        CloudField.View view = current(level);
        float target = view != null ? 1f : 0f;
        float step = dt / FADE_SECONDS;
        weight = target > weight ? Math.min(target, weight + step) : Math.max(target, weight - step);
        if (view != null) {
            if (!wanted) {
                Atmosphera.LOGGER.info("[Atmosphera] Cloud field shown ({} cells of {} blocks, sim tick {})",
                        view.latest().size(), view.latest().cellSize(), view.latest().simTick());
            }
            wanted = true;
        } else if (weight <= 0f) {
            if (wanted) {
                Atmosphera.LOGGER.info("[Atmosphera] Cloud field gone; clouds back to the analytic path");
            }
            wanted = false;
            if (shown != null) {
                shown = null;
                releaseSnapshots();
            }
            histValid = false;
        }
    }

    /**
     * Redraws the targets when due. Call inside the cloud pass's GL state snapshot; it binds units 11-15 and leaves
     * them bound to 0, and leaves its own framebuffer bound (the caller binds its next target).
     *
     * @param frameX the camera's position in the drift frame (world x minus {@code CloudWeather.lowX})
     */
    static void draw(ClientLevel level, long frame, double frameX, double frameZ, CloudStyle style, float lifeCos,
                     float lifeSin, float lifeOn) {
        if (!wanted || compileFailed) {
            return;
        }
        CloudField.View view = current(level);
        if (view == null) {
            view = shown; // fading out: keep the last field
            if (view == null) {
                return;
            }
        }
        if (view != shown || dirty) {
            dirty = false;
            if (!uploadView(view)) {
                return;
            }
            shown = view;
            lastDrawFrame = -1;
        }
        float gain = (float) (AtmospheraConfig.coverage.get() / 0.5);
        if (FieldDev.legacy()) {
            if (lastDrawFrame >= 0 && frame - lastDrawFrame < 2) {
                return;
            }
        } else if (lastDrawFrame >= 0 && System.nanoTime() - lastDrawNanos < REDRAW_NANOS && gain == lastGain
                && Math.floor(frameX / TEXEL) * TEXEL == centreX && Math.floor(frameZ / TEXEL) * TEXEL == centreZ) {
            // 0.16.1: at most 20 times a second (it was every other frame: 125 times a second at 250 FPS) unless the
            // targets' centre moved or the coverage changed. The crossfade moves under 2% in that time at 5 s keyframes
            // (0.16.7: eased, up to 1.5 times the linear rate mid-fade).
            return;
        }
        long drawNanos = System.nanoTime();
        lastDrawNanos = drawNanos;
        lastGain = gain;
        if (program == null && !compile()) {
            return;
        }
        if (targetA == 0 && !createTargets()) {
            return;
        }
        GpuTimers.begin("atmosphera_field");
        lastDrawFrame = frame;
        double oldCentreX = centreX, oldCentreZ = centreZ;
        centreX = Math.floor(frameX / TEXEL) * TEXEL;
        centreZ = Math.floor(frameZ / TEXEL) * TEXEL;
        // 0.17.3 (AR-10): B eases from the last composite (the same drift-frame place: shifted by the centre's move).
        float ease = 1f;
        float histDu = 0f, histDv = 0f;
        if (histValid) {
            float dt = Math.min((drawNanos - histNanos) / 1e9f, WIND_EASE_SECONDS);
            ease = 1f - (float) Math.exp(-Math.max(dt, 0f) / WIND_EASE_SECONDS);
            histDu = (float) ((centreX - oldCentreX) / SPAN);
            histDv = (float) ((centreZ - oldCentreZ) / SPAN);
        }
        CloudField.Snapshot latest = view.latest();
        CloudField.Snapshot previous = view.previous();

        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        // 0.17.3: B is drawn into the older of its two textures, easing from the one the march read until now.
        int writeB = targetBHist;
        int readB = targetB;
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, writeB, 0);
        GL11C.glViewport(0, 0, SIZE, SIZE);
        // Unit 10: the cloud pass binds its own texture there after this (CloudPass, the layers texture).
        bind(10, readB);
        bind(12, SNAP[0]);
        bind(13, SNAP[1]);
        bind(14, previous != null ? SNAP[2] : SNAP[0]);
        bind(15, previous != null ? SNAP[3] : SNAP[1]);
        bind(11, CloudNoise.weather());
        Program p = program;
        GlCalls.useProgram(p.id);
        GL20C.glUniform1i(p.u[0], 12);
        GL20C.glUniform1i(p.u[1], 13);
        GL20C.glUniform1i(p.u[2], 14);
        GL20C.glUniform1i(p.u[3], 15);
        GL20C.glUniform1i(p.u[4], 11);
        // Snapshot uv of the targets' centre and per texel: (frame position / cell - origin) / size.
        snapUniform(p.u[5], latest);
        snapUniform(p.u[6], previous != null ? previous : latest);
        float k = 1f;
        float elapsed = 0f;
        float span = 1f;
        if (previous != null) {
            float seconds = (System.nanoTime() - view.receivedNanos()) / 1e9f;
            // 0.16.7 (AR-4): the real keyframe interval, not the simulated one (catching up, a 20 s simulated interval
            // came every 5 s, so the fade never finished and snapped to the next keyframe); eased at both ends.
            float interval = keyframeGap > 0f ? 0.9f * keyframeGap : (latest.simTick() - previous.simTick()) / 20f;
            span = latest.jump() ? JUMP_FADE_SECONDS : Math.max(1f, Math.min(10f, interval));
            float t = clamp01(seconds / span);
            k = t * t * (3f - 2f * t);
            elapsed = Math.min(seconds, span);
        }
        // 0.17.2 (AR-10): x seconds into the crossfade, y its length, z/w snapshot uv per block (latest, previous):
        // the shader carries each snapshot's clouds along the field's own wind, so they move between keyframes
        // instead of fading out in one place and in at the next (no advection across a jump).
        CloudField.Snapshot prevOrLatest = previous != null ? previous : latest;
        GL20C.glUniform4f(p.u[11], elapsed, span, 1f / (latest.cellSize() * (float) latest.size()),
                latest.jump() ? 0f : 1f / (prevOrLatest.cellSize() * (float) prevOrLatest.size()));
        // x crossfade, y coverage gain (the player's cumulus amount; 50% is the field as simulated), z the steering
        // wind's speed scale (blocks a second at 1), w the field cells' size in texels of the targets
        GL20C.glUniform4f(p.u[7], k, Math.min(gain, 2f), 12f, latest.cellSize() / TEXEL);
        double weatherSize = style.weatherSize();
        GL20C.glUniform4f(p.u[8], frac(centreX / weatherSize), frac(centreZ / weatherSize),
                (float) (TEXEL / weatherSize), (float) (SIZE * 0.5));
        GL20C.glUniform4f(p.u[9], CloudWeather.windX * CloudWeather.steerSpeed,
                CloudWeather.windZ * CloudWeather.steerSpeed, lifeCos, lifeSin);
        // y: 0.16.7 (AR-3) the most cloud water reaches at night, under the closed sheet (from 0.9), so stars show
        // through gaps in a storm deck (1 by day).
        GL20C.glUniform4f(p.u[10], lifeOn, 1f - 0.14f * CloudWeather.night, 0f, 0f);
        GL20C.glUniform1i(p.u[12], 10);
        GL20C.glUniform4f(p.u[13], histDu, histDv, ease, 0f);
        GlslPrograms.drawFullscreen();
        for (int unit = 10; unit <= 15; unit++) {
            bind(unit, 0);
        }
        // bindTargets() hands out the one just drawn
        targetB = writeB;
        targetBHist = readB;
        histValid = true;
        histNanos = drawNanos;
        rect(latest, previous);
        GpuTimers.end("atmosphera_field");
    }

    /** Binds the targets to units 6 and 7 for the cloud programs (the caller saves and restores those units). */
    static void bindTargets() {
        bind(6, targetA);
        bind(7, targetB);
    }

    /**
     * The march's offsets: x, z the camera minus the targets' centre in the drift frame (blocks), 1 / span, and the
     * field's weight; and the valid rectangle (blocks from the targets' centre).
     */
    static void params(double frameX, double frameZ, float[] off, float[] rect) {
        off[0] = (float) (frameX - centreX);
        off[1] = (float) (frameZ - centreZ);
        off[2] = 1f / SPAN;
        off[3] = targetA != 0 && lastDrawFrame >= 0 ? weight : 0f;
        System.arraycopy(RECT, 0, rect, 0, 4);
    }

    /** For /atmosphera status. */
    public static String describe() {
        CloudField.View view = CloudField.view();
        if (view == null) {
            return "Field: none (analytic clouds)";
        }
        CloudField.Snapshot s = view.latest();
        return String.format(java.util.Locale.ROOT, "Field: %s, weight %.2f, tick %d, %dx%d cells of %d, %s",
                wanted ? "shown" : "off", weight, s.simTick(), s.size(), s.size(), s.cellSize(),
                view.previous() != null ? "two snapshots" : "one snapshot");
    }

    private static void snapUniform(int location, CloudField.Snapshot s) {
        double cells = (double) s.cellSize() * s.size();
        GL20C.glUniform4f(location, (float) ((centreX - (double) s.originCellX() * s.cellSize()) / cells),
                (float) ((centreZ - (double) s.originCellZ() * s.cellSize()) / cells), (float) (TEXEL / cells),
                s.size());
    }

    /** The intersection of both snapshots' windows, in blocks from the targets' centre. */
    private static void rect(CloudField.Snapshot a, CloudField.Snapshot b) {
        double minX = (double) a.originCellX() * a.cellSize();
        double minZ = (double) a.originCellZ() * a.cellSize();
        double maxX = minX + (double) a.size() * a.cellSize();
        double maxZ = minZ + (double) a.size() * a.cellSize();
        if (b != null) {
            minX = Math.max(minX, (double) b.originCellX() * b.cellSize());
            minZ = Math.max(minZ, (double) b.originCellZ() * b.cellSize());
            maxX = Math.min(maxX, (double) (b.originCellX() + b.size()) * b.cellSize());
            maxZ = Math.min(maxZ, (double) (b.originCellZ() + b.size()) * b.cellSize());
        }
        double half = SPAN * 0.5;
        RECT[0] = (float) Math.max(minX - centreX, -half);
        RECT[1] = (float) Math.max(minZ - centreZ, -half);
        RECT[2] = (float) Math.min(maxX - centreX, half);
        RECT[3] = (float) Math.min(maxZ - centreZ, half);
    }

    /**
     * 0.17.17: inside the lib's tight unpacking. The game and other mods leave a row length set after their own
     * uploads (272 texels in the crash this fixes), and with it the driver read past the snapshot buffer.
     */
    private static boolean uploadView(CloudField.View view) {
        Uploads.begin(4);
        try {
            return uploadSnapshots(view);
        } finally {
            Uploads.end();
        }
    }

    private static boolean uploadSnapshots(CloudField.View view) {
        CloudField.Snapshot latest = view.latest();
        CloudField.Snapshot previous = view.previous();
        // The previous snapshot usually is the one already in the latest slots: swap instead of uploading it again.
        if (shown != null && previous != null && shown.latest() == previous && SNAP[0] != 0) {
            swap(0, 2);
            swap(1, 3);
            int t = SNAP_SIZE[0];
            SNAP_SIZE[0] = SNAP_SIZE[1];
            SNAP_SIZE[1] = t;
        } else if (previous != null && !uploadSnapshot(previous, 2)) {
            return false;
        }
        return uploadSnapshot(latest, 0);
    }

    private static void swap(int a, int b) {
        int t = SNAP[a];
        SNAP[a] = SNAP[b];
        SNAP[b] = t;
    }

    /** Only inside an {@link Uploads} batch ({@link #uploadView}). */
    private static boolean uploadSnapshot(CloudField.Snapshot s, int slot) {
        int n = s.size();
        int bytes = n * n * 4;
        if (upload == null || upload.capacity() < bytes) {
            if (upload != null) {
                NativeMemory.free(upload);
            }
            upload = NativeMemory.alloc(CloudField.MAX_SIZE * CloudField.MAX_SIZE * 4);
        }
        int sizeSlot = slot / 2;
        for (int group = 0; group < 2; group++) {
            int index = slot + group;
            if (SNAP[index] == 0 || SNAP_SIZE[sizeSlot] != n) {
                if (SNAP[index] == 0) {
                    SNAP[index] = GpuResources.texture("Atmosphera cloud field snapshot");
                }
                GL13C.glActiveTexture(GL13C.GL_TEXTURE12);
                GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, SNAP[index]);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
                GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, n, n, 0, GL11C.GL_RGBA,
                        GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                GpuResources.textureBytes(SNAP[index], (long) bytes);
            }
            upload.clear();
            upload.put(s.data(), group * bytes, bytes).flip();
            GL13C.glActiveTexture(GL13C.GL_TEXTURE12);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, SNAP[index]);
            GlCalls.texSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, 0, n, n, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, upload);
        }
        SNAP_SIZE[sizeSlot] = n;
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
        return true;
    }

    private static boolean createTargets() {
        targetA = target("Atmosphera cloud field A", false);
        // 0.17.3: float, so an ease of a thousandth a draw (60 s at 20 draws a second) is not lost to rounding
        targetB = target("Atmosphera cloud field B", true);
        targetBHist = target("Atmosphera cloud field B history", true);
        histValid = false;
        fbo = GpuResources.framebuffer("Atmosphera cloud field");
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, targetA, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, targetB, 0);
        GL20C.glDrawBuffers(new int[] {GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_COLOR_ATTACHMENT1});
        if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            Atmosphera.LOGGER.error("[Atmosphera] Cloud field framebuffer incomplete; clouds stay analytic");
            releaseTargets();
            compileFailed = true;
            return false;
        }
        return true;
    }

    private static int target(String name, boolean wide) {
        int id = GpuResources.texture(name);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE12);
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, id);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        if (wide) {
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA32F, SIZE, SIZE, 0, GL11C.GL_RGBA, GL11C.GL_FLOAT,
                    (ByteBuffer) null);
        } else {
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, SIZE, SIZE, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE,
                    (ByteBuffer) null);
        }
        GpuResources.textureBytes(id, (long) SIZE * SIZE * (wide ? 16 : 4));
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
        return id;
    }

    private static boolean compile() {
        int id = GlslPrograms.compile("Atmosphera cloud field", GlslPrograms.FULLSCREEN_VERTEX,
                GlslPrograms.header() + GLSL);
        if (id == 0) {
            Atmosphera.LOGGER.error("[Atmosphera] The cloud field program did not compile; clouds stay analytic");
            compileFailed = true;
            return false;
        }
        program = new Program(id, com.solarbiscuit.atmosphera.lib.gpu.PostProgram.locate(id, "u_LatestA", "u_LatestB",
                "u_PrevA", "u_PrevB", "u_Weather", "u_SnapLatest", "u_SnapPrev", "u_Mix", "u_WeatherP", "u_Steer",
                "u_LifeOn", "u_Adv", "u_HistB", "u_Hist"));
        return true;
    }

    private static void bind(int unit, int texture) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, texture);
    }

    private static float frac(double v) {
        return (float) (v - Math.floor(v));
    }

    private static void releaseSnapshots() {
        for (int i = 0; i < SNAP.length; i++) {
            if (SNAP[i] != 0) {
                GpuResources.deleteTexture(SNAP[i]);
                SNAP[i] = 0;
            }
        }
        SNAP_SIZE[0] = SNAP_SIZE[1] = 0;
    }

    private static void releaseTargets() {
        if (fbo != 0) {
            GpuResources.deleteFramebuffer(fbo);
            fbo = 0;
        }
        if (targetA != 0) {
            GpuResources.deleteTexture(targetA);
            GpuResources.deleteTexture(targetB);
            GpuResources.deleteTexture(targetBHist);
            targetA = targetB = targetBHist = 0;
        }
        histValid = false;
        lastDrawFrame = -1;
    }

    /** Frees everything; the next frame with a field rebuilds it. */
    static void release() {
        releaseTargets();
        releaseSnapshots();
        shown = null;
        dirty = true;
        if (program != null) {
            GpuResources.deleteProgram(program.id);
            program = null;
        }
        compileFailed = false;
    }

    /** The client left a level: forget the field and its weight (the next one fades in again). */
    static void forgetLevel() {
        histValid = false;
        weight = 0f;
        wanted = false;
        lastKeyframeNanos = 0L;
        keyframeGap = 0f;
        keyframeSim = 0f;
        lastSimTick = Long.MIN_VALUE;
        shown = null;
        dirty = true;
    }

    private record Program(int id, int[] u) {
    }

    /**
     * Each target texel is a position in the drift frame; the snapshots are sampled there (cloud water bicubic,
     * monotone: clamped to its four nearest cells, as the field's own advection), crossfaded, and combined with the
     * static weather texture as detail.
     */
    private static final String GLSL = """
            in vec2 v_Uv;
            layout(location = 0) out vec4 fieldA;
            layout(location = 1) out vec4 fieldB;
            uniform sampler2D u_LatestA;
            uniform sampler2D u_LatestB;
            uniform sampler2D u_PrevA;
            uniform sampler2D u_PrevB;
            uniform sampler2D u_Weather;
            uniform vec4 u_SnapLatest; // xy snapshot uv of the targets' centre, z uv per texel, w cells per side
            uniform vec4 u_SnapPrev;
            uniform vec4 u_Mix;        // x crossfade to the latest, y coverage gain, z wind speed scale, w cell in texels
            uniform vec4 u_WeatherP;   // xy weather uv of the targets' centre, z weather uv per texel, w half size
            uniform vec4 u_Steer;      // xy steering wind (blocks a second), zw cos, sin of the life phase
            uniform vec4 u_LifeOn;     // x life cycle on, y coverage cap (0.16.7: 0.86 at night, 1 by day)
            uniform vec4 u_Adv;        // 0.17.2: x seconds into the crossfade, y its length, z/w snapshot uv per block (latest, previous; w 0 after a jump)
            uniform sampler2D u_HistB; // 0.17.3: the wind drawn the time before
            uniform vec4 u_Hist;       // 0.17.3: xy uv shift to the same place in it, z how far to ease towards now (1 = no history)

            float cr(float a, float b, float c, float d, float t) {
                float t2 = t * t;
                float v = 0.5 * (2.0 * b + (c - a) * t + (2.0 * a - 5.0 * b + 4.0 * c - d) * t2
                        + (3.0 * b - a - 3.0 * c + d) * t2 * t);
                return clamp(v, min(b, c), max(b, c));
            }

            // Monotone Catmull-Rom of the red channel (cloud water) at a snapshot uv.
            float bicubicQ(sampler2D tex, vec2 uv, float n) {
                vec2 st = uv * n - 0.5;
                vec2 i = floor(st);
                vec2 f = st - i;
                float rows[4];
                for (int j = 0; j < 4; j++) {
                    int y = int(clamp(i.y + float(j) - 1.0, 0.0, n - 1.0));
                    float v[4];
                    for (int k = 0; k < 4; k++) {
                        int x = int(clamp(i.x + float(k) - 1.0, 0.0, n - 1.0));
                        v[k] = texelFetch(tex, ivec2(x, y), 0).r;
                    }
                    rows[j] = cr(v[0], v[1], v[2], v[3], f.x);
                }
                return cr(rows[0], rows[1], rows[2], rows[3], f.y);
            }

            // Outside the window the field reads as empty (as the server's unfilled cells).
            float inside(vec2 uv) {
                return step(0.0, uv.x) * step(0.0, uv.y) * step(uv.x, 1.0) * step(uv.y, 1.0);
            }

            void main() {
                vec2 texel = floor(v_Uv * u_WeatherP.w * 2.0) - u_WeatherP.w + 0.5;
                vec2 uvL = u_SnapLatest.xy + texel * u_SnapLatest.z;
                vec2 uvP = u_SnapPrev.xy + texel * u_SnapPrev.z;
                // 0.17.2 (AR-10): advected crossfade. The previous snapshot's clouds are carried forward along their
                // residual wind (the field lives in the drift frame, so that is how they move) by the time into the
                // fade, the latest one's back by the time left, so a moving cloud slides from one keyframe to the next
                // instead of shrinking to two half-strength copies and growing back (a pulse every keyframe).
                vec2 windP = (textureLod(u_PrevB, uvP, 0.0).rg * 255.0 - 128.0) * 0.25;
                vec2 windL = (textureLod(u_LatestB, uvL, 0.0).rg * 255.0 - 128.0) * 0.25;
                uvP -= windP * (u_Adv.x * u_Adv.w);
                uvL += windL * ((u_Adv.y - u_Adv.x) * u_Adv.z) * step(1e-9, u_Adv.w);
                float inL = inside(uvL);
                float inP = inside(uvP);
                vec4 aL = textureLod(u_LatestA, uvL, 0.0) * inL;
                vec4 aP = textureLod(u_PrevA, uvP, 0.0) * inP;
                aL.r = bicubicQ(u_LatestA, uvL, u_SnapLatest.w) * inL;
                aP.r = bicubicQ(u_PrevA, uvP, u_SnapPrev.w) * inP;
                vec4 bL = textureLod(u_LatestB, uvL, 0.0);
                vec4 bP = textureLod(u_PrevB, uvP, 0.0);
                vec4 a = mix(aP, aL, u_Mix.x);
                vec4 b = mix(bP, bL, u_Mix.x);

                vec4 w = textureLod(u_Weather, u_WeatherP.xy + texel * u_WeatherP.z, 0.0);
                // Coverage: the field's cloud water round the player's amount, with the static texture's detail as the
                // analytic path adds it to the deck's mean.
                float q = clamp(a.r * u_Mix.y, 0.0, u_LifeOn.y);
                float lc = clamp(q + (w.r - 0.5) * 1.3 * smoothstep(0.0, 0.25, q), 0.0, 1.0);
                lc = max(lc, smoothstep(0.9, 1.0, q));
                // Type: the field's vertical development (cumulus < 0.5, congestus < 0.85, cumulonimbus above) with a
                // little of the static type as detail.
                float type = clamp(a.g + (w.g - 0.5) * 0.3, 0.0, 1.0);
                // Life: young cloud forms, mature cloud holds, old cloud dissolves; the static phase adds variety.
                // 0.17.2 (AR-10): within 0.35 to 0.85 (was 0.15 to 1: tops rose and sank by a third and dying cloud
                // frayed away), and the static phase is the analytic path's gentle cosine.
                float env = smoothstep(0.0, 0.15, a.a) * (1.0 - smoothstep(0.55, 1.0, a.a));
                float life = 0.35 + 0.5 * env;
                if (u_LifeOn.x > 0.0) {
                    vec2 pv = w.ba * 2.0 - 1.0;
                    float rx = (pv.x * u_Steer.z - pv.y * u_Steer.w) / max(length(pv), 1e-3);
                    float staticEnv = 0.6 + 0.25 * rx;
                    life = mix(life, staticEnv, 0.3 * smoothstep(0.3, 0.8, length(pv)));
                }
                fieldA = vec4(lc, type, a.b, clamp(life, 0.0, 1.0));

                // Wind: the steering flow plus the field's residual (signed bytes, 0.25 blocks a second a step).
                vec2 residual = (b.rg * 255.0 - 128.0) * 0.25;
                vec2 wind = u_Steer.xy + residual;
                float instab = b.a;
                // 0.17.3 (AR-10): eased over about a minute (gusts and each keyframe's new residual moved it in seconds,
                // and the march's tower lean, cloud streets and fractus moved every cloud with it).
                vec2 hUv = v_Uv + u_Hist.xy;
                if (u_Hist.z < 1.0 && all(greaterThanEqual(hUv, vec2(0.0))) && all(lessThanEqual(hUv, vec2(1.0)))) {
                    vec4 h = textureLod(u_HistB, hUv, 0.0);
                    vec2 hWind = (h.rg * 2.0 - 1.0) * (h.b * u_Mix.z);
                    wind = mix(hWind, wind, u_Hist.z);
                    instab = mix(h.a, instab, u_Hist.z);
                }
                float speed = length(wind);
                vec2 dir = speed > 1e-3 ? wind / speed : vec2(1.0, 0.0);
                fieldB = vec4(dir * 0.5 + 0.5, clamp(speed / u_Mix.z, 0.0, 1.0), instab);
            }
            """;
}
