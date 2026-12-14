package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;

import com.mojang.blaze3d.systems.RenderSystem;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHost;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.world.CloudCover;
import com.solarbiscuit.atmosphera.lib.world.CloudShadowShader;
import com.solarbiscuit.atmosphera.lib.world.SkySource;
import com.solarbiscuit.atmosphera.lib.world.SunSource;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

/**
 * Atmosphera's clouds: one post pass at the lib's {@code CLOUDS} stage (vanilla's cloud slot, after particles, before
 * weather), in four steps:
 * <ol>
 *   <li>march at 1/divisor resolution into two targets: in-scattered light plus transmittance, and the cloud distance
 *       plus the march limit (scene depth, which holds NeoVoxy/Voxy LODs, and Distant Horizons' depth);</li>
 *   <li>temporal resolve with last frame's result, reprojected by cloud distance (MEDIUM and HIGH);</li>
 *   <li>a depth-aware upsample composited over the scene ({@code scene * T + light});</li>
 *   <li>a 2x1 probe of the transmittance towards the sun and moon, read back a few frames later without stalling,
 *       for {@link CloudCover#sunCover()} (Lumis dims its rays and lens flare by it).</li>
 * </ol>
 * The resolved low-resolution texture (alpha = transmittance) is what {@link CloudCover#transmittanceTexture()} hands
 * to other mods.
 */
public final class CloudPass {

    private static AtmosFeature feature;
    private static AtmosFeature shadowFeature;
    private static AtmosFeature lodShadowFeature;
    private static Program shadow;
    private static final float[] SHADOW_REL = new float[2];
    private static Program march;
    private static Program resolve;
    private static Program composite;
    private static Program probe;
    /** 0.4.0 "Mirror": the clouds of the sky-view map (128x64, RGBA16F: premultiplied light, transmittance). */
    private static Program map;
    static final int MAP_W = 128;
    static final int MAP_H = 64;
    private static final int MAP_ROWS = 16;
    private static int mapTexture;
    private static int mapFbo;
    private static int mapRow;
    private static long mapFrame = -1;
    private static int[] resolveReproject;
    /** 0.17.8 (AR-15): the quarter march's reconstruction (full-resolution clouds and depth from the half march). */
    private static Program recon;
    private static int[] reconReproject;
    private static boolean compileFailed;

    private static RenderTargets.Target low;
    private static RenderTargets.Target lowDepth;
    /** 0.2.7: altocumulus and cirrus, outside the temporal history (RGBA16F: rgb light, a transmittance). */
    private static RenderTargets.Target thinTarget;
    private static RenderTargets.History history;
    private static int lowDivisor;
    private static int mrtFbo;
    /** 0.17.8 (AR-15): the quarter march (MEDIUM, HIGH): march targets at half the clouds' resolution. */
    private static boolean quarterTargets;
    private static RenderTargets.Target fullDepth;
    /** 0.17.12: the thin decks' history at full resolution (the quarter march only). */
    private static RenderTargets.History thinHistory;
    private static final int[] RECON_FBO = new int[2];
    /** Per framebuffer: clouds, depth, width, height, thin decks (all 0 until attached). */
    private static final int[][] RECON_ATTACHED = new int[2][5];
    private static int reconSlot;
    /** This frame's pixel in each 2x2 block (Bayer order over four frames), and the full size; 0 when off. */
    private static final float[] SUB = new float[4];
    private static final int[][] SUB_ORDER = {{0, 0}, {1, 1}, {1, 0}, {0, 1}};

    private static int output;
    private static long outputFrame = -1;
    private static boolean fabulousLogged;

    private static final Vector3f LOOK = new Vector3f();
    private static final float[] SKY = new float[3];
    private static final int[] DRAW_BUFFERS = {GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_COLOR_ATTACHMENT1,
            GL30C.GL_COLOR_ATTACHMENT2};

    private CloudPass() {
    }

    public static void register() {
        feature = AtmosFeature.builder(Atmosphera.MOD_ID, "clouds")
                .provides(Capability.CLOUDS)
                .uses(AtmosFeature.Uses.WORLD_PASS)
                .switchedBy(AtmospheraConfig.clouds)
                .register();
        PostPasses.register(feature, PostPasses.Stage.CLOUDS, 0, "atmosphera_clouds", CloudPass::render);
        FieldCompose.register();
        // Cloud shadows (0.2.0): drawn in the cloud pass; a feature of their own so they can be switched and so the
        // overlap guard can see them.
        shadowFeature = AtmosFeature.builder(Atmosphera.MOD_ID, "cloud_shadows")
                .provides(Capability.CLOUD_SHADOWS)
                .uses(AtmosFeature.Uses.WORLD_PASS)
                .switchedBy(AtmospheraConfig.shadows)
                .register();
        // 0.16.4: the same shadows on LOD terrain (NeoVoxy or Distant Horizons) without Lumis: the lib's LOD cloud
        // shade, which stands down while Lumis's LOD sun shading (it applies them itself) is active.
        lodShadowFeature = AtmosFeature.builder(Atmosphera.MOD_ID, "lod_cloud_shadows")
                .uses(AtmosFeature.Uses.TERRAIN_SHADER)
                .switchedBy(AtmospheraConfig.shadows)
                .enabledWhen(() -> AtmospheraConfig.shadows.enabled().get() && AtmospheraConfig.lodCloudShadows.get())
                .register();
        CloudShadowShader.applyOnLods(lodShadowFeature);
        // 0.16.5: Distant Horizons' own clouds are hidden while these draw (lib 0.13.8); they return when these stop.
        com.solarbiscuit.atmosphera.lib.compat.lod.LodHostClouds.register(Atmosphera.MOD_ID,
                () -> AtmospheraConfig.dhCloudOverride.get() && drawing());
        CloudCover.register(feature, new CloudCover.Provider() {
            @Override
            public float sunCover() {
                return drawing() ? SunProbe.sunCover() : 0f;
            }

            @Override
            public float moonCover() {
                return drawing() ? SunProbe.moonCover() : 0f;
            }

            @Override
            public float deckBase() {
                return CloudWeather.base;
            }

            @Override
            public float flash() {
                return drawing() && AtmospheraConfig.lightning.get() ? Lightning.intensity() : 0f;
            }

            @Override
            public int transmittanceTexture() {
                // Only this frame's or last frame's result: never a texture from a frame long gone.
                return AtmosClient.frame() - outputFrame <= 1 ? output : 0;
            }

            @Override
            public int shadowTexture() {
                return shadowFeature.isActive() && drawing() ? CloudShadow.texture(AtmosClient.frame()) : 0;
            }

            @Override
            public boolean shadowParams(float[] out) {
                Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                return CloudShadow.params(out, camera.x, camera.z);
            }
        });
    }

    public static AtmosFeature feature() {
        return feature;
    }

    /** The top of the low deck (world y) while the clouds are drawn, else NaN (0.6.0: the sky's horizon above it). */
    public static float deckTop() {
        return drawing() ? CloudWeather.base + CloudWeather.thickness : Float.NaN;
    }

    /** How much of the sun the clouds cover now, 0..1 (the sun probe), for the bows. */
    public static float sunCover() {
        return SunProbe.sunCover();
    }

    /** The cloud map for the sky view (0.4.0), or 0 when the clouds were not drawn lately. Render thread. */
    public static int cloudMap() {
        return mapTexture != 0 && AtmosClient.frame() - mapFrame <= 2 ? mapTexture : 0;
    }

    /**
     * Whether Atmosphera draws clouds right now (feature active, not Fabulous, vanilla option followed if asked). Vanilla's
     * clouds are hidden while this is true ({@code OptionsCloudsMixin}). Any thread.
     */
    public static boolean drawing() {
        if (feature == null || !feature.isActive()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (Minecraft.useShaderTransparency()) {
            return false;
        }
        return !AtmospheraConfig.followVanilla.get() || mc.options.cloudStatus().get() != CloudStatus.OFF;
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (Minecraft.useShaderTransparency()) {
            if (!fabulousLogged) {
                fabulousLogged = true;
                Atmosphera.LOGGER.warn("[Atmosphera] Atmosphera clouds are off under Fabulous graphics (its separate cloud "
                        + "target is not supported yet). Use Fancy graphics for Atmosphera clouds.");
            }
            return;
        }
        fabulousLogged = false;
        if (!drawing() || Float.isNaN(level.effects().getCloudHeight())) {
            return; // no clouds in this dimension (the Nether, the End)
        }
        if (!CloudNoise.ready() || compileFailed) {
            return;
        }
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable()) {
            return;
        }
        // 0.16.0: the synoptic field switches the programs' define (once per change, through a recompile).
        // 0.16.1: so does the dev A/B between the 0.16.1 and 0.16.0 field paths (FieldDev, off in normal use).
        FieldDev.tick(fieldCompiled && FieldCompose.weight() >= 1f);
        if (march != null && (fieldCompiled != FieldCompose.defined() || legacyCompiled != FieldDev.legacy())) {
            releasePrograms();
        }
        if (march == null && !compile()) {
            return;
        }

        Vec3 camera = ctx.camera();
        CloudWeather.update(level, ctx.partialTick(), camera.x, camera.y, camera.z);
        com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents.ensure(level, ctx.partialTick());
        Lightning.update(level, ctx.partialTick(), camera.x, camera.y, camera.z, CloudWeather.thunder,
                CloudWeather.base, CloudWeather.thickness,
                (float) Math.min(0.25, Math.max(0.0, com.solarbiscuit.atmosphera.lib.wind.AtmosClock.deltaSeconds())));
        if (AtmospheraConfig.regional.get()) {
            RegionMap.update(level, camera.x, camera.z, CloudWeather.dryness(), CloudWeather.coldness(),
                    CloudWeather.windX, CloudWeather.windZ);
        }
        AtmospheraConfig.Quality quality = AtmospheraConfig.quality.get();
        // 0.17.0: the cap per tier (was 360 lines, 720 on HIGH).
        int cap = quality.capLines;
        int divisor = Math.max(quality.divisor, (scene.height() + cap - 1) / cap);
        boolean temporal = quality.temporal && AtmospheraConfig.debug.get() == 0 && !"off".equals(JITTER_TEST);
        // 0.17.8 (AR-15): the quarter march, on the full-resolution tiers (MEDIUM, HIGH) with the temporal resolve.
        boolean quarter = temporal && quality.divisor == 1 && AtmospheraConfig.quarterMarch.get();
        int marchDivisor = quarter ? divisor * 2 : divisor;
        if (low == null || lowDivisor != marchDivisor || quarterTargets != quarter) {
            releaseTargets();
            // Linear filtering (0.2.5): the composite's fast path takes one bilinear fetch instead of four.
            low = RenderTargets.create("Atmosphera clouds", marchDivisor, GL30C.GL_RGBA16F, true);
            // RGBA16F since 0.2.7: x low deck distance, y march limit, w all decks' transmittance (for Lumis).
            lowDepth = RenderTargets.create("Atmosphera cloud depth", marchDivisor, GL30C.GL_RGBA16F, false);
            thinTarget = RenderTargets.create("Atmosphera thin clouds", marchDivisor, GL30C.GL_RGBA16F, true);
            if (quarter) {
                fullDepth = RenderTargets.create("Atmosphera cloud depth (full)", divisor, GL30C.GL_RGBA16F, false);
                thinHistory = RenderTargets.history("Atmosphera thin clouds", divisor, GL30C.GL_RGBA16F);
            }
            lowDivisor = marchDivisor;
            quarterTargets = quarter;
        }
        if (!low.ensure(scene) || !lowDepth.ensure(scene) || !thinTarget.ensure(scene)
                || (fullDepth != null && !fullDepth.ensure(scene)) || (thinHistory != null && !thinHistory.ensure(scene))) {
            return;
        }
        if (temporal) {
            if (history == null) {
                history = RenderTargets.history("Atmosphera clouds", divisor, GL30C.GL_RGBA16F);
            }
            if (!history.ensure(scene)) {
                temporal = false;
            } else if (!ctx.continuous()) {
                history.invalidate();
            }
        } else if (history != null) {
            history.release();
            history = null;
        }

        long frame = AtmosClient.frame();
        int dhTexture = AtmospheraConfig.lodDepth.get() ? LodHost.depthTexture(frame) : 0;
        FrameUniforms.update(frame);
        GlStateSnapshot saved = GlStateSnapshot.save();
        boolean fieldUnits = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // 0. The synoptic field's targets (0.16.0), in the drift frame round the camera.
            FIELD_OFF[3] = 0f;
            if (fieldCompiled && FieldCompose.weight() > 0f) {
                if (preparedFrame != frame) {
                    prepare(ctx, camera, quality, frame);
                }
                double frameX = camera.x - CloudWeather.lowX;
                double frameZ = camera.z - CloudWeather.lowZ;
                FieldCompose.draw(level, frame, frameX, frameZ, CloudStyle.current(), V[V_LIFE], V[V_LIFE + 1],
                        V[V_LIFE + 2]);
                FieldCompose.params(frameX, frameZ, FIELD_OFF, FIELD_RECT);
                // Units 6 and 7 are tracked by vanilla's GlStateManager: put back what was bound there. 0.16.8
                // (PF-ATM-6): what GlStateManager has cached for them (lib 0.14.0), not two driver round trips a frame;
                // the driver only when the cache is not readable.
                for (int i = 0; i < 2; i++) {
                    FIELD_SAVED[i] = com.solarbiscuit.atmosphera.lib.gpu.GlStateCache.cachedTexture2D(6 + i);
                    if (FIELD_SAVED[i] < 0) {
                        GL13C.glActiveTexture(GL13C.GL_TEXTURE6 + i);
                        FIELD_SAVED[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                    }
                }
                fieldUnits = true;
                FieldCompose.bindTargets();
            }
            // 1. March (MRT: colour + depth targets).
            GpuTimers.begin("atmosphera_march");
            if (!bindMrt()) {
                return;
            }
            bind(11, GL11C.GL_TEXTURE_2D, dhTexture);
            bind(12, GL11C.GL_TEXTURE_2D, scene.depthTexture());
            bind(13, GL12C.GL_TEXTURE_3D, CloudNoise.shape());
            bind(14, GL12C.GL_TEXTURE_3D, CloudNoise.detail());
            bind(15, GL11C.GL_TEXTURE_2D, CloudNoise.weather());
            bind(10, GL11C.GL_TEXTURE_2D, CloudNoise.layers());
            bind(9, GL11C.GL_TEXTURE_2D, RegionMap.texture());
            GlCalls.useProgram(march.id());
            int[] sub = SUB_ORDER[(int) (frame & 3L)];
            if (quarter) {
                SUB[0] = sub[0];
                SUB[1] = sub[1];
                SUB[2] = fullDepth.width();
                SUB[3] = fullDepth.height();
            }
            setCommon(march, ctx, camera, quality, frame, temporal, dhTexture != 0, stack);
            java.util.Arrays.fill(SUB, 0f);
            GlslPrograms.drawFullscreen();
            GpuTimers.end("atmosphera_march");

            // 2. Temporal resolve.
            int clouds = low.texture();
            int thinClouds = thinTarget.texture();
            int depthTexture = lowDepth.texture();
            if (quarter) {
                GpuTimers.begin("atmosphera_resolve");
                RenderTargets.Target target = history.current();
                RenderTargets.Target thinNow = thinHistory.current();
                if (!bindRecon(target, thinNow)) {
                    return;
                }
                bind(11, GL11C.GL_TEXTURE_2D, thinTarget.texture());
                bind(10, GL11C.GL_TEXTURE_2D, thinHistory.previous().texture());
                bind(13, GL11C.GL_TEXTURE_2D, low.texture());
                bind(14, GL11C.GL_TEXTURE_2D, history.previous().texture());
                bind(15, GL11C.GL_TEXTURE_2D, lowDepth.texture());
                Program p = recon;
                GlCalls.useProgram(p.id());
                GL20C.glUniform1i(p.u(0), 13);
                GL20C.glUniform1i(p.u(1), 15);
                GL20C.glUniform1i(p.u(2), 14);
                GL20C.glUniformMatrix4fv(p.u(3), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
                GL20C.glUniform4i(p.u(4), history.valid() && thinHistory.valid() ? 1 : 0, sub[0], sub[1], 0);
                GL20C.glUniform1i(p.u(5), 11);
                GL20C.glUniform1i(p.u(6), 10);
                ctx.bindReproject(reconReproject, stack);
                GlslPrograms.drawFullscreen();
                clouds = target.texture();
                thinClouds = thinNow.texture();
                depthTexture = fullDepth.texture();
                history.swap();
                thinHistory.swap();
                // The march's own textures back on these units: the passes below read the layer texture there.
                bind(10, GL11C.GL_TEXTURE_2D, CloudNoise.layers());
                bind(11, GL11C.GL_TEXTURE_2D, dhTexture);
                GpuTimers.end("atmosphera_resolve");
            } else if (temporal) {
                GpuTimers.begin("atmosphera_resolve");
                RenderTargets.Target target = history.current();
                target.bindWrite();
                bind(13, GL11C.GL_TEXTURE_2D, low.texture());
                bind(14, GL11C.GL_TEXTURE_2D, history.previous().texture());
                bind(15, GL11C.GL_TEXTURE_2D, lowDepth.texture());
                Program p = resolve;
                GlCalls.useProgram(p.id());
                GL20C.glUniform1i(p.u(0), 13);
                GL20C.glUniform1i(p.u(1), 15);
                GL20C.glUniform1i(p.u(2), 14);
                GL20C.glUniformMatrix4fv(p.u(3), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
                GL20C.glUniform4i(p.u(4), history.valid() ? 1 : 0, 0, 0, 0);
                ctx.bindReproject(resolveReproject, stack);
                GlslPrograms.drawFullscreen();
                clouds = target.texture();
                history.swap();
                GpuTimers.end("atmosphera_resolve");
            }
            // Handed to other mods (CloudCover): the depth target's alpha holds every deck's transmittance this frame.
            output = depthTexture;
            outputFrame = frame;

            // 3. Composite over the scene colour (scene * T + light); the scene depth stays sampleable.
            GpuTimers.begin("atmosphera_composite");
            if (RenderTargets.bindColorOnly(scene)) {
                bind(13, GL11C.GL_TEXTURE_2D, clouds);
                bind(14, GL11C.GL_TEXTURE_2D, thinClouds);
                bind(15, GL11C.GL_TEXTURE_2D, depthTexture);
                Program p = composite;
                GlCalls.useProgram(p.id());
                GL20C.glUniform1i(p.u(0), 13);
                GL20C.glUniform1i(p.u(1), 14);
                GL20C.glUniform1i(p.u(2), 15);
                GL20C.glUniform1i(p.u(3), 12);
                GL20C.glUniformMatrix4fv(p.u(4), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
                // z: from above the altocumulus the thin decks lie in front of the low deck. 0.8.0: with the
                // altocumulus in the low deck's output the thin target holds the cirrus alone.
                int thinFrom = altoVolume(quality) ? AtmospheraConfig.highHeight.get() : AtmospheraConfig.midHeight.get();
                GL20C.glUniform4f(p.u(5), AtmospheraConfig.farDistance.get(), AtmospheraConfig.debug.get() > 0 ? 1f : 0f,
                        camera.y > thinFrom ? 1f : 0f, 0f);
                GL11C.glEnable(GL11C.GL_BLEND);
                GL14C.glBlendFuncSeparate(GL11C.GL_ONE, GL11C.GL_SRC_ALPHA, GL11C.GL_ZERO, GL11C.GL_ONE);
                GlslPrograms.drawFullscreen();
                GL11C.glDisable(GL11C.GL_BLEND);
            }
            GpuTimers.end("atmosphera_composite");

            // 4. Sun and moon cover for other mods (2 pixels; read back later).
            bind(13, GL12C.GL_TEXTURE_3D, CloudNoise.shape());
            bind(14, GL12C.GL_TEXTURE_3D, CloudNoise.detail());
            bind(15, GL11C.GL_TEXTURE_2D, CloudNoise.weather());
            GpuTimers.begin("atmosphera_probe");
            if (SunProbe.begin(0.1f)) {
                GlCalls.useProgram(probe.id());
                setCommon(probe, ctx, camera, quality, frame, false, false, stack);
                GL20C.glUniform4f(probe.u(Program.PROBE0), SunSource.dirX(), SunSource.dirY(), SunSource.dirZ(), 0f);
                GL20C.glUniform4f(probe.u(Program.PROBE1), -SunSource.dirX(), -SunSource.dirY(), -SunSource.dirZ(), 0f);
                GlslPrograms.drawFullscreen();
                SunProbe.end();
            }
            GpuTimers.end("atmosphera_probe");

            // 5. Cloud shadow map (0.2.0), read by terrain, LODs and Lumis through the lib's atmos_cloudShadow.
            if (shadowFeature.isActive()) {
                GpuTimers.begin("atmosphera_shadow");
                int res = quality.shadowResolution;
                float planeY = CloudWeather.base + 0.4f * CloudWeather.thickness;
                if (CloudShadow.begin(res, camera.x, camera.z, planeY, SHADOW_REL)) {
                    GlCalls.useProgram(shadow.id());
                    setCommon(shadow, ctx, camera, quality, frame, false, false, stack);
                    GL20C.glUniform4i(shadow.u(Program.INFO), lowDivisor, (int) (frame & 0xFFFF),
                            quality.shadowSteps, 1);
                    GL20C.glUniform4f(shadow.u(Program.PROBE0), SunSource.dirX(), SunSource.dirY(), SunSource.dirZ(), 0f);
                    GL20C.glUniform4f(shadow.u(Program.PROBE1), SHADOW_REL[0], SHADOW_REL[1], CloudShadow.SIZE_BLOCKS, planeY);
                    GlslPrograms.drawFullscreen();
                    CloudShadow.end(frame);
                }
                GpuTimers.end("atmosphera_shadow");
            }

            // 6. Cloud map for the sky view (0.4.0 "Mirror": clouds in water reflections). 0.6.2: 16 of 64 rows every
            // other frame (same 8-frame refresh); so few pixels cost the march's latency, not their number, so half
            // the draws is about half the cost.
            if (map != null && com.solarbiscuit.atmosphera.lib.world.SkyView.wanted()
                    && (mapTexture == 0 || (frame & 1L) == 0L)) {
                GpuTimers.begin("atmosphera_cloudmap");
                boolean fresh = mapTexture == 0;
                if (!fresh || createMap()) {
                    bind(13, GL12C.GL_TEXTURE_3D, CloudNoise.shape());
                    bind(14, GL12C.GL_TEXTURE_3D, CloudNoise.detail());
                    bind(15, GL11C.GL_TEXTURE_2D, CloudNoise.weather());
                    bind(10, GL11C.GL_TEXTURE_2D, CloudNoise.layers());
                    GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, mapFbo);
                    GL11C.glViewport(0, 0, MAP_W, MAP_H);
                    if (!fresh) {
                        GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
                        GL11C.glScissor(0, mapRow, MAP_W, MAP_ROWS);
                    }
                    GlCalls.useProgram(map.id());
                    setCommon(map, ctx, camera, quality, frame, false, false, stack);
                    GL20C.glUniform4i(map.u(Program.INFO), lowDivisor, (int) (frame & 0xFFFF),
                            quality.mapSteps, 1);
                    // w: the angle one map texel covers (for the thin layers' mip level).
                    GL20C.glUniform4f(map.u(Program.FORWARD), LOOK.x, LOOK.y, LOOK.z, 0.05f);
                    GL20C.glUniform4f(map.u(Program.PROBE0), camera.y > AtmospheraConfig.midHeight.get() ? 1f : 0f, 0f, 0f, 0f);
                    GlslPrograms.drawFullscreen();
                    GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
                    mapRow = (mapRow + MAP_ROWS) % MAP_H;
                    mapFrame = frame;
                }
                GpuTimers.end("atmosphera_cloudmap");
            }
        } finally {
            for (int unit = 8; unit <= 15; unit++) {
                GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
                GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
                GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, 0);
            }
            if (fieldUnits) {
                for (int i = 0; i < 2; i++) {
                    GL13C.glActiveTexture(GL13C.GL_TEXTURE6 + i);
                    GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, FIELD_SAVED[i]);
                }
            }
            saved.restore();
        }
    }

    /** The cloud map's texture and framebuffer (0.4.0); the first draw fills every row. */
    private static boolean createMap() {
        mapTexture = com.solarbiscuit.atmosphera.lib.gpu.GpuResources.texture("Atmosphera cloud map");
        GL13C.glActiveTexture(GL13C.GL_TEXTURE15);
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, mapTexture);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA16F, MAP_W, MAP_H, 0, GL11C.GL_RGBA, GL11C.GL_FLOAT,
                (java.nio.ByteBuffer) null);
        com.solarbiscuit.atmosphera.lib.gpu.GpuResources.textureBytes(mapTexture, (long) MAP_W * MAP_H * 8);
        mapFbo = com.solarbiscuit.atmosphera.lib.gpu.GpuResources.framebuffer("Atmosphera cloud map");
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, mapFbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, mapTexture, 0);
        GL20C.glDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0);
        if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            Atmosphera.LOGGER.error("Atmosphera cloud map framebuffer incomplete; no clouds in reflections");
            releaseMap();
            map = null;
            return false;
        }
        return true;
    }

    private static void releaseMap() {
        if (mapFbo != 0) {
            com.solarbiscuit.atmosphera.lib.gpu.GpuResources.deleteFramebuffer(mapFbo);
            mapFbo = 0;
        }
        if (mapTexture != 0) {
            com.solarbiscuit.atmosphera.lib.gpu.GpuResources.deleteTexture(mapTexture);
            mapTexture = 0;
        }
        mapFrame = -1;
    }

    private static void bind(int unit, int target, int texture) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GlCalls.bindTexture(target, texture);
    }

    /** Binds an own framebuffer with the colour and depth targets as attachments 0 and 1. */
    private static boolean bindMrt() {
        if (mrtFbo == 0) {
            mrtFbo = com.solarbiscuit.atmosphera.lib.gpu.GpuResources.framebuffer("Atmosphera cloud march");
        }
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, mrtFbo);
        // The targets are recreated on resize, often with the same ids. 0.16.8 (PF-ATM-7): attached, given their draw
        // buffers and checked only when an id or a size changed, no longer every frame (the status check can make the
        // driver wait). 0.17.13: a recreated target with the same id and size does NOT keep its attachment (the
        // framebuffer holds on to the deleted texture), so releaseTargets clears mrtAttached.
        int a = low.texture();
        int b = lowDepth.texture();
        int c = thinTarget.texture();
        if (a != mrtAttached[0] || b != mrtAttached[1] || c != mrtAttached[2] || low.width() != mrtAttached[3]
                || low.height() != mrtAttached[4]) {
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, a, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, b, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT2, GL11C.GL_TEXTURE_2D, c, 0);
            GL20C.glDrawBuffers(DRAW_BUFFERS);
            if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                Atmosphera.LOGGER.error("Atmosphera cloud framebuffer incomplete; clouds off");
                compileFailed = true;
                java.util.Arrays.fill(mrtAttached, 0);
                return false;
            }
            mrtAttached[0] = a;
            mrtAttached[1] = b;
            mrtAttached[2] = c;
            mrtAttached[3] = low.width();
            mrtAttached[4] = low.height();
        }
        GL11C.glViewport(0, 0, low.width(), low.height());
        return true;
    }

    /**
     * 0.17.8 (AR-15): the reconstruction's framebuffer: this frame's history targets (clouds, thin decks) and the
     * full-resolution depth. 0.17.12: one framebuffer for each side of the history pair, so attachments and the status
     * check (the driver may wait on it) are only redone when a target changed, not every frame.
     */
    private static boolean bindRecon(RenderTargets.Target target, RenderTargets.Target thin) {
        int a = target.texture();
        int b = fullDepth.texture();
        int c = thin.texture();
        int slot = RECON_ATTACHED[0][0] == a ? 0 : RECON_ATTACHED[1][0] == a ? 1 : reconSlot ^ 1;
        reconSlot = slot;
        int[] reconAttached = RECON_ATTACHED[slot];
        if (RECON_FBO[slot] == 0) {
            RECON_FBO[slot] = com.solarbiscuit.atmosphera.lib.gpu.GpuResources.framebuffer("Atmosphera cloud reconstruction");
        }
        GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, RECON_FBO[slot]);
        if (a != reconAttached[0] || b != reconAttached[1] || c != reconAttached[4] || fullDepth.width() != reconAttached[2]
                || fullDepth.height() != reconAttached[3]) {
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, a, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, b, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT2, GL11C.GL_TEXTURE_2D, c, 0);
            GL20C.glDrawBuffers(DRAW_BUFFERS);
            if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                Atmosphera.LOGGER.error("Atmosphera cloud reconstruction framebuffer incomplete; clouds off");
                compileFailed = true;
                java.util.Arrays.fill(reconAttached, 0);
                return false;
            }
            reconAttached[0] = a;
            reconAttached[1] = b;
            reconAttached[2] = fullDepth.width();
            reconAttached[3] = fullDepth.height();
            reconAttached[4] = c;
        }
        GL11C.glViewport(0, 0, fullDepth.width(), fullDepth.height());
        return true;
    }

    /** 0.16.8: the march framebuffer's attached texture ids and size (all 0 until attached; see {@link #bindMrt}). */
    private static final int[] mrtAttached = new int[5];

    /** The per-frame uniform values (0.2.0: computed once per frame, then only uploaded per program). */
    /** 0.17.2 (AR-10): world seconds of one turn of the cloud life cycle at 100% (was 600). */
    private static final double LIFE_CYCLE_SECONDS = 1200.0;
    private static final float[] V = new float[96];
    /** 0.16.0: the field's offsets and valid rectangle for the march ({@link FieldCompose#params}). */
    private static final float[] FIELD_OFF = new float[4];
    private static final float[] FIELD_RECT = new float[4];
    private static final int[] FIELD_SAVED = new int[2];
    /** 0.16.0: whether the programs were compiled with {@code ATMOSPHERA_FIELD}. */
    private static boolean fieldCompiled;
    /** 0.16.1: whether the programs were compiled with the dev switch for the 0.16.0 field path ({@link FieldDev}). */
    private static boolean legacyCompiled;
    private static final float[] LOW_SUN = new float[3];
    private static final float[] HIGH_SUN = new float[3];
    // 0.17.1: the cell slot of the removed cell style (after V_SCALE) is gone.
    /**
     * 0.17.19: a test knob for the cloud flicker, {@code cloud_jitter} in the lib's dev properties (smoke runs:
     * {@code --dev=cloud_jitter=...}): {@code fixed} keeps each pixel's march offset frame after frame, {@code half}
     * puts every sample in the middle of its step, {@code off} also turns the temporal resolve off. Unset: normal.
     */
    static final String JITTER_TEST = com.solarbiscuit.atmosphera.lib.client.DevFlags.text("cloud_jitter", "");
    private static final float JITTER_MODE = "half".equals(JITTER_TEST) ? 3f : "fixed".equals(JITTER_TEST) ? 2f : 1f;

    private static final int V_CAMERA = 0, V_FORWARD = 4, V_DECK = 8, V_TYPE = 12, V_LAYERS = 16, V_SHAPE_OFF = 20,
            V_WEATHER_OFF = 24, V_SCALE = 28, V_LIGHT_DIR = 32, V_LIGHT_COL = 36, V_AMB_TOP = 40,
            V_AMB_BOTTOM = 44, V_HAZE = 48, V_TINT = 52, V_MARCH = 56, V_STORM = 60, V_FLASH = 64, V_REGION = 68,
            V_LOCAL = 72, V_LIGHT_HIGH = 76, V_AMB_SUN = 80, V_LIFE = 84, V_KINDS = 88, V_KINDS2 = 92;
    private static final int[] V_SLOTS = {Program.CAMERA, Program.FORWARD, Program.DECK, Program.TYPE, Program.LAYERS,
            Program.SHAPE_OFF, Program.WEATHER_OFF, Program.SCALE, Program.LIGHT_DIR, Program.LIGHT_COL,
            Program.AMB_TOP, Program.AMB_BOTTOM, Program.HAZE, Program.TINT, Program.MARCH, Program.STORM,
            Program.FLASH, Program.REGION_OFF, Program.LOCAL, Program.LIGHT_HIGH, Program.AMB_SUN, Program.LIFE,
            Program.KINDS, Program.KINDS2};
    private static long preparedFrame = -1;
    private static boolean preparedDetail;

    private static void put(int at, float x, float y, float z, float w) {
        V[at] = x;
        V[at + 1] = y;
        V[at + 2] = z;
        V[at + 3] = w;
    }

    /**
     * Everything the cloud programs share for this frame, computed once (0.2.0). Until 0.1.6 each program (march,
     * probe) recomputed it, including the game's sky and cloud colours (biome blends that allocate), which showed as
     * about 0.17 ms of idle GPU time inside the pass at 1440p.
     */
    private static void prepare(PostPasses.Context ctx, Vec3 camera, AtmospheraConfig.Quality quality, long frame) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        CloudStyle style = CloudStyle.current();
        float partial = ctx.partialTick();
        preparedFrame = frame;
        preparedDetail = quality.detail && style.detail() > 0f;

        int radius = AtmospheraConfig.curvature.get();
        put(V_CAMERA, (float) camera.y, AtmospheraConfig.farDistance.get(), radius > 0 ? 0.5f / radius : 0f,
                CloudWeather.hazeDistance);
        LOOK.set(mc.gameRenderer.getMainCamera().getLookVector());
        // w: the angle one cloud pixel covers (for the thin layers' mip level): 2 tan(fovY / 2) / lines. 0.17.12: with
        // the quarter march a pixel of the rebuilt picture, not of the half-size march (that level was one too blurry).
        float lines = fullDepth != null && fullDepth.height() > 0 ? fullDepth.height()
                : low != null && low.height() > 0 ? low.height() : 360f;
        put(V_FORWARD, LOOK.x, LOOK.y, LOOK.z, 2f / (Math.max(ctx.projection().m11(), 1e-3f) * lines));

        put(V_DECK, CloudWeather.base, Math.max(8f, CloudWeather.thickness), CloudWeather.coverage,
                style.extinction() * AtmospheraConfig.density.get().floatValue());
        put(V_TYPE, CloudWeather.stratiform, CloudWeather.deckTowers, style.softness(), style.detail());
        put(V_LAYERS, AtmospheraConfig.midHeight.get(), AtmospheraConfig.highHeight.get(),
                CloudWeather.midCover, CloudWeather.highCover);
        // 0.13.0 "Cloud life": the life cycle's phase (the same on every client: world time), and the cloud kinds.
        // 0.17.2 (AR-10): one turn is 20 minutes at 100% (was 10), so a cloud grows for 10 minutes and fades for 10.
        float lifeSpeed = AtmospheraConfig.lifeSpeed.get().floatValue();
        double lifeTurn = CloudWeather.lifeFreeze >= 0f ? CloudWeather.lifeFreeze
                : com.solarbiscuit.atmosphera.lib.wind.AtmosClock.worldSeconds(level, partial) * lifeSpeed / LIFE_CYCLE_SECONDS;
        double lifeAngle = 2.0 * Math.PI * (lifeTurn - Math.floor(lifeTurn));
        float lifeOn = lifeSpeed <= 0f && CloudWeather.lifeFreeze < 0f ? 0f : 1f;
        put(V_LIFE, (float) Math.cos(lifeAngle), (float) Math.sin(lifeAngle), lifeOn, 0.7f);
        // z, 0.17.2 (AR-11): heaped cumulus 1 on, 0 off; -1 off with nothing else in the low deck (no sheets, rain, storm
        // or weather field), so the march skips the deck.
        float heaped = 1f;
        if (!AtmospheraConfig.lowDeck.get()) {
            boolean deckEmpty = CloudWeather.stratiform < 0.01f && CloudWeather.deckTowers < 0.01f
                    && CloudWeather.towers < 0.01f && !(fieldCompiled && FieldCompose.weight() > 0f);
            heaped = deckEmpty ? -1f : 0f;
        }
        // 0.17.7 (AR-16): the cloud type switches. y: Cumulonimbus off takes the convection (towers before storms).
        boolean towersOn = AtmospheraConfig.cumulonimbus.get();
        put(V_KINDS, CloudWeather.scShare, towersOn ? CloudWeather.conv : 0f, heaped, CloudWeather.ccCover);
        // x Cumulonimbus on (the field's towers), y the field's sheets kept (Stratus where dry, Nimbostratus in rain),
        // z Stratus on (the regional sheets of cold biomes).
        float stratusOn = AtmospheraConfig.stratus.get() ? 1f : 0f;
        float nimboOn = AtmospheraConfig.nimbostratus.get() ? 1f : 0f;
        float rainShare = Math.max(0f, Math.min(1f, CloudWeather.rain));
        put(V_KINDS2, towersOn ? 1f : 0f, stratusOn + (nimboOn - stratusOn) * rainShare, stratusOn, 0f);

        // Noise positions: world position minus drift, as a fraction of each tile (double precision here).
        double lowX = camera.x - CloudWeather.lowX;
        double lowZ = camera.z - CloudWeather.lowZ;
        double highX = camera.x - CloudWeather.highX;
        double highZ = camera.z - CloudWeather.highZ;
        float highSize = style.weatherSize() * 0.35f;
        // 0.10.0: the shape and detail noise also drift on their own (CloudWeather.evoX), against the cover map.
        double shapeX = lowX - CloudWeather.evoX;
        double shapeZ = lowZ - CloudWeather.evoZ;
        put(V_SHAPE_OFF, frac(shapeX / style.shapeSize()), frac(shapeZ / style.shapeSize()),
                frac(shapeX / style.detailSize()), frac(shapeZ / style.detailSize()));
        // 0.17.11: wrapped every 64 tiles, not every tile: the thin decks read their patches at scales that do not repeat
        // per tile (0.27, 0.31, a turned 1.9), so their patches jumped whenever the offset wrapped (each 2150 blocks of
        // drift or travel on the high deck). 64 tiles keep the float steps under 0.03 blocks.
        put(V_WEATHER_OFF, wrapTiles(lowX / style.weatherSize()), wrapTiles(lowZ / style.weatherSize()),
                wrapTiles(highX / highSize), wrapTiles(highZ / highSize));
        put(V_SCALE, 1f / style.shapeSize(), 1f / style.detailSize(), 1f / style.weatherSize(), 1f / highSize);

        // Light: the sun by day, carrying on a little below the horizon (clouds stay lit after sunset), else the moon.
        float sx = SunSource.dirX();
        float sy = SunSource.dirY();
        float sz = SunSource.dirZ();
        float overcast = 1f - 0.55f * CloudWeather.wet - 0.2f * CloudWeather.thunder;
        // 0.12.0: the sunlight's colour from the sky model's transmittance at each deck's height (low deck about 2 km,
        // altocumulus and cirrus about 8 km): red and dim through the long path at sunrise and sunset, and gone once
        // the Earth's shadow reaches that height, so high clouds glow on after the low ones have gone grey. Before the
        // sky tables exist (or without them), the fixed ramp of 0.11.
        boolean modelled = com.solarbiscuit.atmosphera.atmosphera.sky.SkyModel.sunlight(2.0, sy, LOW_SUN)
                && com.solarbiscuit.atmosphera.atmosphera.sky.SkyModel.sunlight(8.0, sy, HIGH_SUN);
        if (!modelled) {
            float sun = smoothstep(-0.14f, 0.04f, sy);
            float warm = smoothstep(-0.06f, 0.42f, sy);
            LOW_SUN[0] = HIGH_SUN[0] = sun;
            LOW_SUN[1] = HIGH_SUN[1] = sun * lerp(0.42f, 0.96f, warm);
            LOW_SUN[2] = HIGH_SUN[2] = sun * lerp(0.2f, 0.9f, warm);
        }
        float sunHigh = Math.max(HIGH_SUN[0], Math.max(HIGH_SUN[1], HIGH_SUN[2]));
        if (sunHigh > 0.02f) {
            // 0.12.1: the sunlight follows the sky's exposure (a darker sky with clouds as bright as before read as a
            // white mass round the sun), gently: 85% at the new default, 100% where the old 100% was.
            float gain = Math.min(1.1f, 0.55f + 0.45f * (float) Math.sqrt(
                    com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.exposureRatio()));
            float intensity = 1.15f * overcast * gain;
            put(V_LIGHT_DIR, sx, sy, sz, 1f);
            put(V_LIGHT_COL, intensity * LOW_SUN[0], intensity * LOW_SUN[1], intensity * LOW_SUN[2], style.forward());
            put(V_LIGHT_HIGH, intensity * HIGH_SUN[0], intensity * HIGH_SUN[1], intensity * HIGH_SUN[2], 0f);
            // Golden hour: the sunlit horizon bounces warm light onto the sides and bases facing the sun.
            float golden = (1f - smoothstep(0.03f, 0.35f, sy)) * smoothstep(-0.12f, -0.02f, sy) * overcast;
            put(V_AMB_SUN, 0.22f * golden * LOW_SUN[0], 0.22f * golden * LOW_SUN[1], 0.22f * golden * LOW_SUN[2], golden);
        } else {
            // 0.9.0: a lunar eclipse takes most of the moonlight off the clouds.
            // 0.16.7 (AR-3): the weather takes less of the moonlight (40% of the way back to clear): a storm deck at
            // night is dark grey, not black.
            float moon = 0.22f * level.getMoonBrightness() * lerp(overcast, 1f, 0.4f)
                    * com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents.moonLightScale();
            put(V_LIGHT_DIR, -sx, -sy, -sz, 0f);
            put(V_LIGHT_COL, 0.78f * moon, 0.86f * moon, moon, style.forward());
            put(V_LIGHT_HIGH, 0.78f * moon, 0.86f * moon, moon, 0f);
            put(V_AMB_SUN, 0f, 0f, 0f, 0f);
        }
        // 0.3.0: the drawn sky's colour (Atmosphera's own sky through the lib's SkySource), else vanilla's.
        if (!SkySource.skyColor(SKY)) {
            Vec3 sky = level.getSkyColor(camera, partial);
            SKY[0] = (float) sky.x;
            SKY[1] = (float) sky.y;
            SKY[2] = (float) sky.z;
        }
        float[] fog = RenderSystem.getShaderFogColor();
        // 0.12.1: under a closed deck the light from above is the deck's own grey, dimmer than a clear sky's blue.
        float deck = smoothstep(0.6f, 1.0f, CloudWeather.coverage);
        float skyGrey = 0.2126f * SKY[0] + 0.7152f * SKY[1] + 0.0722f * SKY[2];
        // 0.16.7 (AR-3): at night the deck does not dim it, and a faint floor keeps a storm deck's base off black.
        float night = CloudWeather.night;
        float ambDim = 1f - 0.3f * deck * (1f - night);
        put(V_AMB_TOP, (lerp(SKY[0], skyGrey, 0.5f * deck) * 0.9f + 0.015f) * ambDim + 0.015f * night,
                (lerp(SKY[1], skyGrey, 0.5f * deck) * 0.9f + 0.017f) * ambDim + 0.018f * night,
                (lerp(SKY[2], skyGrey, 0.5f * deck) * 0.9f + 0.02f) * ambDim + 0.025f * night, style.ambient());
        put(V_AMB_BOTTOM, fog[0] * 0.5f, fog[1] * 0.5f, fog[2] * 0.52f, style.powder());
        put(V_HAZE, fog[0], fog[1], fog[2], CloudWeather.darken);

        int rgb = AtmospheraConfig.tint.rgb();
        float tr = com.solarbiscuit.atmosphera.lib.util.Colors.red(rgb);
        float tg = com.solarbiscuit.atmosphera.lib.util.Colors.green(rgb);
        float tb = com.solarbiscuit.atmosphera.lib.util.Colors.blue(rgb);
        if (AtmospheraConfig.levelCloudColor.get()) {
            // Only the hue of the game's cloud colour (vanilla darkens it at night and in rain, which the
            // lighting above already does); Atmospherics' per-biome cloud colours come through here.
            Vec3 cloud = level.getCloudColor(partial);
            double max = Math.max(1e-3, Math.max(cloud.x, Math.max(cloud.y, cloud.z)));
            tr *= (float) (cloud.x / max);
            tg *= (float) (cloud.y / max);
            tb *= (float) (cloud.z / max);
        }
        put(V_TINT, tr, tg, tb, AtmospheraConfig.brightness.get().floatValue());
        // 0.8.0: mammatus under the storm deck (thunder, a few minutes after it, or forced), and the low sun that
        // shines in under the deck and lights their sunward sides.
        int pouches = com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents.mammatusMode();
        float mammatus = !AtmospheraConfig.mammatus.get() || pouches == com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents.OFF
                ? 0f : pouches == com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents.ON ? -1f
                : AtmospheraConfig.stormShapes.get() && CloudWeather.mammatus > 0.1f
                ? (CloudWeather.mammatus - 0.1f) / 0.9f : 0f;
        float underSun = 0.8f * smoothstep(0.34f, 0.08f, sy) * smoothstep(-0.06f, 0f, sy);
        put(V_MARCH, AtmospheraConfig.marchNear.get() ? 1f : 0f, mammatus, AtmospheraConfig.marchThirdOctave.get() ? 1f : 0f,
                underSun);
        // 0.5.0 "Storm": anvils, mammatus and shelf clouds in thunder, rain shafts in rain, lightning, and the regional
        // map (biomes and terrain around). Each switchable.
        boolean storms = AtmospheraConfig.stormShapes.get();
        put(V_STORM, storms && AtmospheraConfig.cumulonimbus.get() ? CloudWeather.towers : 0f, CloudWeather.windX, CloudWeather.windZ,
                AtmospheraConfig.rainShafts.get() ? CloudWeather.rain : 0f);
        float flash = AtmospheraConfig.lightning.get() ? Lightning.STATE[3] : 0f;
        put(V_FLASH, Lightning.STATE[0], Lightning.STATE[1], Lightning.STATE[2], flash);
        RegionMap.params(V, V_REGION, camera.x, camera.z);
        if (!AtmospheraConfig.regional.get()) {
            V[V_REGION + 3] = 0f;
        }
        put(V_LOCAL, CloudWeather.dryness(), CloudWeather.coldness(), AtmospheraConfig.regional.get() ? 1f : 0f, 0f);
    }

    /** Whether the altocumulus is marched as a thin volume (0.8.0) instead of drawn as a flat layer. */
    private static boolean altoVolume(AtmospheraConfig.Quality quality) {
        return quality.temporal && AtmospheraConfig.altoVolume.get();
    }

    private static void setCommon(Program p, PostPasses.Context ctx, Vec3 camera, AtmospheraConfig.Quality quality,
                                  long frame, boolean temporal, boolean dh, MemoryStack stack) {
        if (preparedFrame != frame) {
            prepare(ctx, camera, quality, frame);
        }
        // 0.16.8 (PF-ATM-2): sampler units are program state and never change, so they are set once per program (were
        // re-sent in every call, 3-4 programs a frame)
        if (!p.samplersSet()[0]) {
            p.samplersSet()[0] = true;
            GL20C.glUniform1i(p.u(Program.DEPTH), 12);
            GL20C.glUniform1i(p.u(Program.SHAPE), 13);
            GL20C.glUniform1i(p.u(Program.DETAIL), 14);
            GL20C.glUniform1i(p.u(Program.WEATHER), 15);
            GL20C.glUniform1i(p.u(Program.DH), 11);
            GL20C.glUniform1i(p.u(Program.LAYER_TEX), 10);
            GL20C.glUniform1i(p.u(Program.REGION), 9);
            GL20C.glUniform1i(p.u(Program.SKY_HZ), 8);
            if (fieldCompiled) {
                GL20C.glUniform1i(p.u(Program.FIELD_A), 6);
                GL20C.glUniform1i(p.u(Program.FIELD_B), 7);
            }
        }
        // 0.6.5: the sky's horizon colours, so far clouds fade to the colour the terrain's haze and the sky use.
        // 0.8.0: the altocumulus as a thin volume on the tiers with a temporal resolve (45 blocks deep; steps per tier).
        boolean altoVolume = altoVolume(quality);
        GL20C.glUniform4f(p.u(Program.ALTO), altoVolume ? 1f : 0f, 45f, quality.altoSteps,
                V[V_DECK + 3] * 1.6f);
        int skyTable = com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.horizonLut();
        bind(8, GL11C.GL_TEXTURE_2D, skyTable);
        GL20C.glUniform4f(p.u(Program.SKY_HZ_P), com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.sunAzimuth(),
                com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.horizonAngle(), skyTable != 0 ? 1f : 0f,
                com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.horizonExposure());
        GL20C.glUniformMatrix4fv(p.u(Program.INV_VIEW_PROJ), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
        GL20C.glUniform4i(p.u(Program.INFO), lowDivisor, (int) (frame & 0xFFFF), quality.steps, quality.lightSteps);
        GL20C.glUniform4f(p.u(Program.FLAGS), preparedDetail ? 1f : 0f, temporal ? JITTER_MODE : 0f, AtmospheraConfig.debug.get(),
                dh ? 1f : 0f);
        for (int i = 0; i < V_SLOTS.length; i++) {
            int at = i * 4;
            GL20C.glUniform4f(p.u(V_SLOTS[i]), V[at], V[at + 1], V[at + 2], V[at + 3]);
        }
        GL20C.glUniform4f(p.u(Program.SUB), SUB[0], SUB[1], SUB[2], SUB[3]);
        if (fieldCompiled) {
            GL20C.glUniform4f(p.u(Program.FIELD_OFF), FIELD_OFF[0], FIELD_OFF[1], FIELD_OFF[2], FIELD_OFF[3]);
            GL20C.glUniform4f(p.u(Program.FIELD_RECT), FIELD_RECT[0], FIELD_RECT[1], FIELD_RECT[2], FIELD_RECT[3]);
        }
    }

    /** The cloud programs, as {@link #source} takes them. */
    static final int PROG_MARCH = 0, PROG_RESOLVE = 1, PROG_COMPOSITE = 2, PROG_PROBE = 3, PROG_SHADOW = 4, PROG_MAP = 5,
            PROG_RECON = 6;
    /** 0.16.1: the {@code field_ablate} bits in order, each CloudGlsl's {@code ATMOSPHERA_FIELD_<name>} (dev only). */
    static final String[] ABLATE = {"NO_TILT", "NO_STREET", "NO_FRAY", "NO_CONVECTION", "NO_RAYWIND", "NO_FADE", "ONLY",
            "DISCARD"};

    /**
     * One cloud program's fragment source as the game compiles it (0.16.1: also read by the offline GLSL check in
     * {@code tools/common/voxy-glsl-check}, so both build the same text). Without the field the text is that of 0.15.2.
     *
     * @param field  the synoptic field's path ({@code ATMOSPHERA_FIELD})
     * @param ablate dev: parts of the field path taken out ({@link #ABLATE} bits)
     * @param legacy dev: the 0.16.0 field path
     */
    static String source(int program, boolean field, int ablate, boolean legacy) {
        StringBuilder defines = new StringBuilder();
        if (field) {
            defines.append("#define ATMOSPHERA_FIELD\n");
            for (int bit = 0; bit < ABLATE.length; bit++) {
                if ((ablate & (1 << bit)) != 0) {
                    defines.append("#define ATMOSPHERA_FIELD_").append(ABLATE[bit]).append('\n');
                }
            }
            if (legacy) {
                defines.append("#define ATMOSPHERA_FIELD_LEGACY\n");
            }
            if (program == PROG_MAP) {
                defines.append("#define ATMOSPHERA_FIELD_MAP\n");
            }
        }
        String d = defines.toString();
        return switch (program) {
            // 0.17.0: String.valueOf keeps the sources out of the concatenation recipe, whose merged constants (the
            // LOD GLSL plus the march) passed the class file's 64 KB limit for one string.
            case PROG_MARCH -> GlslPrograms.header() + d + LodHost.GLSL + String.valueOf(CloudGlsl.MARCH);
            case PROG_RESOLVE -> GlslPrograms.header() + CloudGlsl.RESOLVE.replace("%REPROJECT%", PostPasses.REPROJECT_GLSL);
            case PROG_COMPOSITE -> GlslPrograms.header() + CloudGlsl.COMPOSITE;
            case PROG_PROBE -> GlslPrograms.header() + d + CloudGlsl.PROBE;
            case PROG_SHADOW -> GlslPrograms.header() + d + CloudGlsl.SHADOW;
            case PROG_MAP -> GlslPrograms.header() + d + LodHost.GLSL + String.valueOf(CloudGlsl.MAP);
            case PROG_RECON -> GlslPrograms.header() + CloudGlsl.RECON.replace("%REPROJECT%", PostPasses.REPROJECT_GLSL);
            default -> throw new IllegalArgumentException("cloud program " + program);
        };
    }

    private static boolean compile() {
        fieldCompiled = FieldCompose.defined();
        legacyCompiled = FieldDev.legacy();
        int ablate = fieldCompiled ? FieldDev.ABLATE : 0;
        march = Program.of("Atmosphera cloud march", source(PROG_MARCH, fieldCompiled, ablate, legacyCompiled));
        resolve = Program.of("Atmosphera cloud resolve", source(PROG_RESOLVE, fieldCompiled, ablate, legacyCompiled),
                "u_Low", "u_LowDepth", "u_History", "u_InvViewProj", "u_Info");
        composite = Program.of("Atmosphera cloud composite", source(PROG_COMPOSITE, fieldCompiled, ablate, legacyCompiled),
                "u_Clouds", "u_Thin", "u_LowDepth", "u_Depth", "u_InvViewProj", "u_Params");
        recon = Program.of("Atmosphera cloud reconstruction", source(PROG_RECON, fieldCompiled, ablate, legacyCompiled),
                "u_Low", "u_LowDepth", "u_History", "u_InvViewProj", "u_Info", "u_Thin", "u_ThinHistory");
        probe = Program.of("Atmosphera sun cover", source(PROG_PROBE, fieldCompiled, ablate, legacyCompiled));
        shadow = Program.of("Atmosphera cloud shadow map", source(PROG_SHADOW, fieldCompiled, ablate, legacyCompiled));
        map = Program.of("Atmosphera cloud map", source(PROG_MAP, fieldCompiled, ablate, legacyCompiled));
        if (fieldCompiled && (ablate != 0 || legacyCompiled)) {
            Atmosphera.LOGGER.info("[Atmosphera] [dev] Cloud programs built with field_ablate={} legacy={}", ablate,
                    legacyCompiled);
        }
        if (march == null || resolve == null || composite == null || probe == null || shadow == null || recon == null) {
            Atmosphera.LOGGER.error("[Atmosphera] Atmosphera clouds are off: a cloud program did not compile (see above)");
            release();
            compileFailed = true;
            return false;
        }
        resolveReproject = PostPasses.locateReproject(resolve.id());
        reconReproject = PostPasses.locateReproject(recon.id());
        return true;
    }

    private static void releaseTargets() {
        if (low != null) {
            low.release();
            lowDepth.release();
            thinTarget.release();
            low = null;
            lowDepth = null;
            thinTarget = null;
            // 0.17.13: new textures often get the deleted ones' ids, and LOW's march and the quarter march have the same
            // size, so nothing would look changed and the march would keep drawing into the deleted textures (the world
            // went black after a live quality change). Forgotten here, they are attached again.
            java.util.Arrays.fill(mrtAttached, 0);
        }
        if (history != null) {
            history.release();
            history = null;
        }
        if (fullDepth != null) {
            fullDepth.release();
            fullDepth = null;
        }
        if (thinHistory != null) {
            thinHistory.release();
            thinHistory = null;
        }
        for (int[] attached : RECON_ATTACHED) {
            java.util.Arrays.fill(attached, 0);
        }
        output = 0;
    }

    /** Frees everything (programs, targets, probe); the next frame rebuilds what it needs. */
    public static void release() {
        releaseTargets();
        SunProbe.release();
        CloudShadow.release();
        RegionMap.release();
        releaseMap();
        FieldCompose.release();
        releasePrograms();
        if (mrtFbo != 0) {
            com.solarbiscuit.atmosphera.lib.gpu.GpuResources.deleteFramebuffer(mrtFbo);
            mrtFbo = 0;
            java.util.Arrays.fill(mrtAttached, 0);
        }
        for (int i = 0; i < RECON_FBO.length; i++) {
            if (RECON_FBO[i] != 0) {
                com.solarbiscuit.atmosphera.lib.gpu.GpuResources.deleteFramebuffer(RECON_FBO[i]);
                RECON_FBO[i] = 0;
                java.util.Arrays.fill(RECON_ATTACHED[i], 0);
            }
        }
        // 0.15.1: the shader reload tries again (a failed compile or framebuffer kept the clouds off for the session).
        compileFailed = false;
    }

    /** The cloud programs only (0.16.0: the field's define changed); targets and maps stay. */
    private static void releasePrograms() {
        for (Program p : new Program[] {march, resolve, composite, probe, shadow, map, recon}) {
            if (p != null) {
                com.solarbiscuit.atmosphera.lib.gpu.GpuResources.deleteProgram(p.id());
            }
        }
        march = resolve = composite = probe = shadow = map = recon = null;
    }

    private static float frac(double v) {
        return (float) (v - Math.floor(v));
    }

    /** {@code v} modulo 64, for tile offsets that patterns at non-whole multiples of the tile also read. */
    private static float wrapTiles(double v) {
        return (float) (v - 64.0 * Math.floor(v / 64.0));
    }

    /** A program with its uniform locations; the common block's names come first, in this order. */
    /** {@code samplersSet}: one flag, set once {@link #setCommon} gave this program its sampler units (0.16.8). */
    private record Program(int id, int[] locations, boolean[] samplersSet) {
        static final String[] COMMON = {"u_Depth", "u_Shape", "u_Detail", "u_Weather", "atmos_DhDepth", "u_InvViewProj",
                "u_Info", "u_Flags", "u_Camera", "u_Forward", "u_Deck", "u_Type", "u_Layers", "u_ShapeOff",
                "u_WeatherOff", "u_Scale", "u_LightDir", "u_LightCol", "u_AmbTop", "u_AmbBottom", "u_Haze",
                "u_Tint", "u_Probe0", "u_Probe1", "u_LayerTex", "u_March", "u_Storm", "u_Flash", "u_RegionOff",
                "u_Local", "u_Region", "u_SkyHz", "u_SkyHzP", "u_Alto", "u_LightColHigh", "u_AmbSun", "u_Life", "u_Kinds",
                "u_FieldA", "u_FieldB", "u_FieldOff", "u_FieldRect", "u_Kinds2", "u_Sub"};
        static final int DEPTH = 0, SHAPE = 1, DETAIL = 2, WEATHER = 3, DH = 4, INV_VIEW_PROJ = 5, INFO = 6, FLAGS = 7,
                CAMERA = 8, FORWARD = 9, DECK = 10, TYPE = 11, LAYERS = 12, SHAPE_OFF = 13, WEATHER_OFF = 14, SCALE = 15,
                LIGHT_DIR = 16, LIGHT_COL = 17, AMB_TOP = 18, AMB_BOTTOM = 19, HAZE = 20, TINT = 21,
                PROBE0 = 22, PROBE1 = 23, LAYER_TEX = 24, MARCH = 25, STORM = 26, FLASH = 27, REGION_OFF = 28,
                LOCAL = 29, REGION = 30, SKY_HZ = 31, SKY_HZ_P = 32, ALTO = 33, LIGHT_HIGH = 34, AMB_SUN = 35,
                LIFE = 36, KINDS = 37, FIELD_A = 38, FIELD_B = 39, FIELD_OFF = 40, FIELD_RECT = 41, KINDS2 = 42, SUB = 43;

        /** Programs built from {@link CloudGlsl#COMMON} locate the common names; others name their own. */
        static Program of(String name, String fragment, String... uniforms) {
            int id = GlslPrograms.compile(name, GlslPrograms.FULLSCREEN_VERTEX, fragment);
            if (id == 0) {
                return null;
            }
            String[] names = uniforms.length > 0 ? uniforms : COMMON;
            return new Program(id, com.solarbiscuit.atmosphera.lib.gpu.PostProgram.locate(id, names), new boolean[1]);
        }

        int u(int index) {
            return locations[index];
        }
    }
}
