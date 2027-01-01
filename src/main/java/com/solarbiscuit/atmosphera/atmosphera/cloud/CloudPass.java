package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.CameraFluid;
import com.solarbiscuit.atmosphera.lib.client.DevFlags;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHost;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHostClouds;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlScratch;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.world.SunSource;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.extensions.IForgeDimensionSpecialEffects;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;

import java.util.List;

/**
 * Atmosphera's clouds in the world image, at the library's CLOUDS stage after the haze (0.24.0; for players since 0.25.0, with
 * the settings of {@link CloudOptions}). While they are off nothing is drawn and nothing is allocated.
 * Each frame: the cloud map is kept up ({@link CloudMap}), strips of the sun map and the dome are drawn ({@link CloudDome}),
 * and the dome is laid over the scene. {@code clouds_debug=map} shows the map instead, as a flat sheet at the clouds' height.
 * <p>
 * For tests, in {@code atmospheralib-dev.properties}: {@code clouds_cycle=off,low,medium,high} takes the qualities in turn,
 * over and over, each for {@code clouds_hold} seconds (30), and logs every change. It wins over the player's quality.
 */
public final class CloudPass {
    /** Blocks from the deck's base to its highest tops. */
    static final float THICKNESS = 224f;

    /** Blocks after which the billows repeat (CLOUD_SHAPE in the shader), and how fast they rise through a cloud (blocks a second). */
    static final double BILLOWS = 640.0;
    static final double CHURN = 0.35;
    /** 1 / the radius (blocks) of the curve on which far clouds sink to the horizon. */
    static final float CURVE = 1f / 60000f;
    /** The most light one block of cloud takes. */
    static final float DENSITY = 0.06f;
    /** Blocks at which the air has taken 63% of a cloud. */
    private static final float HAZE = 6500f;

    private static final boolean FLAT_VIEW = "map".equals(DevFlags.text("clouds_debug", ""));
    private static final PostProgram FLAT = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud map view", "Atmosphera cloud map view",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.FLAT,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_Depth", "u_InvViewProj");

    private static final PostProgram JOIN = new PostProgram(Atmosphera.LOGGER, "Atmosphera clouds", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + LodHost.GLSL + CloudGlsl.DOME + CloudGlsl.JOIN,
            "u_Depth", "u_DomeTo", "u_NearMap", "u_FarMap", "atmos_DhDepth", "u_DomeAtTo", "u_DomeMix", "u_CloudLight", "u_InvViewProj", "u_Forward")
            .early(CloudPass::wantsPrograms);
    /** The qualities a test takes in turn; empty: the player's. */
    private static final String[] CYCLE = DevFlags.text("clouds_cycle", "").isEmpty() ? new String[0] : DevFlags.text("clouds_cycle", "").split(",");
    private static final long HOLD = Long.parseLong(DevFlags.text("clouds_hold", "30")) * 1_000_000_000L;
    private static String qualityName = "";
    /** Null: off for now, by a test or by Video Settings. */
    private static CloudDome.Quality quality;
    /** Until then the game's clouds stay hidden, though ours are being made anew after a change of the settings. */
    private static long graceNanos;
    private static ResourceKey<Level> askedDimension;
    private static List<? extends String> askedList;
    private static boolean listedOff;
    /** The player wants no clouds at all. */
    private static boolean bare;
    private static long firstNanos;
    /** 0.25.14 (AR-27): in a dimension without clouds their textures are freed after this long. */
    static final long KEEP_NANOS = 60_000_000_000L;
    /** When the player was last in a dimension with clouds. */
    private static long belongedNanos;
    private static final CloudLight LIGHT = new CloudLight();
    private static final float[] PLACE = new float[4];

    private static AtmosFeature feature;
    private static long frame = -1L;
    /** The last frame the clouds were there in, seen or hidden by water round the camera. */
    private static long drawnFrame = -10L;
    private static boolean nearDrawn;
    /** World height of the clouds' base. */
    private static double baseY;
    private static long probedNanos;
    private static final float[] BOLTS = new float[4 * CloudBolts.MOST];
    private static boolean boltsThere;
    private static long gameFrame = -10L;
    private static Class<?> effects;
    private static boolean ownClouds;

    private CloudPass() {
    }

    public static void register() {
        feature = AtmosFeature.builder(Atmosphera.MOD_ID, "clouds").uses(AtmosFeature.Uses.WORLD_PASS).switchedBy(CloudOptions.clouds).register();
        PostPasses.register(feature, PostPasses.Stage.CLOUDS, -5, "atmosphera_clouds", CloudPass::render);
        CloudDome.register();
        CloudMirror.register();
        com.solarbiscuit.atmosphera.lib.world.CloudCover.register(feature, CloudShade.INSTANCE);
        com.solarbiscuit.atmosphera.lib.world.SkyView.registerOver(feature, CloudMirror::texture);
        MinecraftForge.EVENT_BUS.addListener(CloudBolts::seen);
        LodHostClouds.register(Atmosphera.MOD_ID, () -> CloudOptions.hideLodClouds.get() && drawing());
        MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent e) -> {
            // under the loading screen the settings may not be there yet
            if (e.phase != TickEvent.Phase.START || AtmosClient.stopped() || Minecraft.getInstance().getOverlay() != null) {
                return;
            }
            boolean aside = standAside();
            bare = aside && CloudOptions.instead.get() == CloudOptions.Instead.NONE;
            GameClouds.update(aside && CloudOptions.instead.get() == CloudOptions.Instead.MINECRAFT);
            pickQuality();
            if (!CloudMap.allocated()) {
                return;
            }
            ClientLevel level = Minecraft.getInstance().level;
            if (feature.isActive() && quality != null && level == null) {
                releaseTextures(false); // 0.25.16: the programs stay for the next world
                Atmosphera.LOGGER.info("[Atmosphera] world left: the clouds' textures were freed");
            } else if (!feature.isActive() || quality == null) {
                release(false);
                Atmosphera.LOGGER.info("[Atmosphera] clouds off: their memory was freed");
            } else if (belongs(level)) {
                belongedNanos = System.nanoTime();
            } else if (longGone(System.nanoTime(), belongedNanos)) {
                releaseTextures(false); // the programs stay: the way back compiles nothing
                Atmosphera.LOGGER.info("[Atmosphera] no clouds in this dimension for a minute: their textures were freed");
            }
        });
    }

    /** 0.25.16: compiled on the title screen, not in the first seconds of a world. */
    static boolean wantsPrograms() {
        return feature != null && feature.isActive();
    }

    public static boolean registered() {
        return feature != null;
    }

    /** True while these clouds stand in for the game's own, which are then not drawn. Render thread. */
    public static boolean drawing() {
        return feature != null && (AtmosClient.frame() - drawnFrame <= 2L
                || graceNanos != 0L && feature.isActive() && quality != null && System.nanoTime() - graceNanos < 0L);
    }

    /** The clouds were there this frame or just before it. */
    static boolean shown() {
        return feature != null && feature.isActive() && AtmosClient.frame() - drawnFrame <= 2L;
    }

    /** The light on them as last worked out. */
    static CloudLight light() {
        return LIGHT;
    }

    static double baseY() {
        return baseY;
    }

    /** These clouds are off by the player's choice, or cannot be drawn in this graphics mode: the game's have the sky. */
    private static boolean standAside() {
        return !CloudOptions.clouds.enabled().get() || Minecraft.useShaderTransparency();
    }

    /** True while the game must not draw its clouds: ours are there, or the player wants none. Render thread. */
    public static boolean hidesGameClouds() {
        return drawing() || bare;
    }

    /** The game is about to draw its own clouds (0.24.0, for tests: a resource pack may have made them invisible). */
    public static void gameDraws() {
        gameFrame = AtmosClient.frame();
    }

    static boolean gameDrew() {
        return AtmosClient.frame() - gameFrame <= 2L;
    }

    /** The quality in use, for tests: the cells of a dome's side, 0 while off. */
    static int qualityShown() {
        return feature == null || !feature.isActive() || quality == null ? 0 : quality.cells();
    }

    static boolean nearDrawn() {
        return nearDrawn && drawing();
    }

    /** Only skies like the overworld's: a sun, clouds at some height, and no renderer of the dimension's own for them. */
    private static boolean belongs(ClientLevel level) {
        DimensionSpecialEffects sky = level.effects();
        if (sky.skyType() != DimensionSpecialEffects.SkyType.NORMAL || !Float.isFinite(sky.getCloudHeight())
                || !level.dimensionType().hasSkyLight() || level.dimensionType().hasCeiling()) {
            return false;
        }
        if (effects != sky.getClass()) {
            effects = sky.getClass();
            ownClouds = drawsOwnClouds(effects);
        }
        List<? extends String> list = CloudOptions.dimensionsOff.get();
        if (askedDimension != level.dimension() || askedList != list) {
            askedDimension = level.dimension();
            askedList = list;
            listedOff = list.contains(askedDimension.location().toString());
        }
        return !ownClouds && !listedOff;
    }

    static boolean longGone(long now, long belonged) {
        return now - belonged > KEEP_NANOS;
    }

    /** Whether a dimension's effects class has a {@code renderClouds} of its own (Forge's hook for modded dimensions). */
    static boolean drawsOwnClouds(Class<?> type) {
        for (java.lang.reflect.Method method : type.getMethods()) {
            if (method.getName().equals("renderClouds") && method.getDeclaringClass() != IForgeDimensionSpecialEffects.class) {
                return true;
            }
        }
        return false;
    }

    private static void render(PostPasses.Context ctx) {
        ClientLevel level = Minecraft.getInstance().level;
        // once a frame, for the main view: a mod that draws the world a second time off screen gets no clouds
        if (level == null || frame == AtmosClient.frame() || Minecraft.useShaderTransparency() || !belongs(level)) {
            return;
        }
        frame = AtmosClient.frame();
        if (quality == null) {
            return;
        }
        belongedNanos = System.nanoTime();
        Vec3 camera = ctx.camera();
        CloudMap.farthest(CloudOptions.look().distance());
        if (!CloudMap.update(level, camera.x, camera.z, ctx.partialTick(), CloudOptions.settings())) {
            return;
        }
        float base = (float) (level.effects().getCloudHeight() + CloudOptions.shape().height() - camera.y);
        if (FLAT_VIEW) {
            if (CameraFluid.get() == FogType.NONE) {
                flat(ctx, base);
            }
            return;
        }
        if (CloudNoise.ready()) {
            clouds(ctx, level, camera, base);
        }
    }

    /** The settings of this frame. */
    private static void pickQuality() {
        long now = System.nanoTime();
        if (CloudOptions.update() && AtmosClient.frame() - drawnFrame <= 2L) {
            graceNanos = now + 1_500_000_000L;
        }
        if (CYCLE.length == 0) {
            boolean follow = CloudOptions.followVanilla.get() && Minecraft.getInstance().options.cloudStatus().get() == CloudStatus.OFF;
            quality = follow ? null : CloudOptions.tier();
            return;
        }
        if (firstNanos == 0L) {
            firstNanos = now;
        }
        String name = CYCLE[(int) ((now - firstNanos) / HOLD % CYCLE.length)];
        if (name.equals(qualityName)) {
            return;
        }
        qualityName = name;
        quality = switch (name) {
            case "off" -> null;
            case "low" -> CloudDome.Quality.LOW;
            case "high" -> CloudDome.Quality.HIGH;
            default -> CloudDome.Quality.MEDIUM;
        };
        Atmosphera.LOGGER.info("[Atmosphera] clouds quality: {}", name);
    }

    private static void clouds(PostPasses.Context ctx, ClientLevel level, Vec3 camera, float base) {
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable()) {
            return;
        }
        float partial = ctx.partialTick();
        FrameUniforms.update(frame);
        SunSource.update(level, partial);
        CloudOptions.Look look = CloudOptions.look();
        LIGHT.set(SunSource.dirX(), SunSource.dirY(), SunSource.dirZ(), 0.3, level.getMoonBrightness(),
                level.getRainLevel(partial) * look.rainDark(), 1f);
        CloudOptions.Links links = CloudOptions.links();
        if (!com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass.drawn()) {
            float[] fog = com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor();
            LIGHT.skybox(fog[0], fog[1], fog[2], links.skybox());
        }
        look.apply(LIGHT, SunSource.dirY());
        boltsThere = CloudBolts.fill(BOLTS, camera, base + camera.y, links.lightning(), System.nanoTime());
        double airX = camera.x - CloudMap.driftX();
        double airZ = camera.z - CloudMap.driftZ();
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glDisable(GL11C.GL_BLEND);
            CloudDome.update(airX, -base, airZ, LIGHT.shade, quality, CloudOptions.shape());
            if (!CloudDome.ready() || !JOIN.ready()) {
                return;
            }
            drawnFrame = frame;
            baseY = base + camera.y;
            long now = System.nanoTime();
            CloudShade.renew();
            CloudShade.probe(airX, -base, airZ, base, LIGHT, Math.min(0.5f, (now - probedNanos) / 1e9f));
            probedNanos = now;
            CloudMirror.draw(airX, -base, airZ, base > 0f ? base : base + THICKNESS < 0f ? -1f : 0f, LIGHT, look.haze() / HAZE,
                    links.mirror(quality));
            if (CameraFluid.get() != FogType.NONE) {
                return;
            }
            // a pixel's width at distance 1
            float cell = 2f / (Math.max(0.1f, ctx.projection().m11()) * scene.height());
            float[] inverse = GlScratch.mat4(ctx.invViewProjection());
            boolean near = CloudDome.near(airX, -base, airZ, scene.depthTexture(), scene.width(), scene.height(), inverse, cell, LIGHT);
            nearDrawn = near;
            float under = base > 0f ? base : base + THICKNESS < 0f ? -1f : 0f;
            if (!CloudDome.far(airX, -base, airZ, under, near, scene.width(), scene.height(), inverse, LIGHT, look.haze() / HAZE)
                    || !RenderTargets.bindColorOnly(scene)) {
                return;
            }
            GL11C.glViewport(0, 0, scene.width(), scene.height());
            int dh = LodHost.depthTexture(frame);
            bind(0, scene.depthTexture());
            bind(1, CloudDome.toTexture());
            bind(2, near ? CloudDome.nearTexture() : 0);
            bind(3, CloudDome.farTexture());
            bind(4, dh);
            GlCalls.useProgram(JOIN.id());
            for (int i = 0; i < 5; i++) {
                GL20C.glUniform1i(JOIN.u(i), PostUnits.unit(i));
            }
            CloudDome.place(true, airX, -base, airZ, PLACE);
            GL20C.glUniform4fv(JOIN.u(5), PLACE);
            GL20C.glUniform4f(JOIN.u(6), 0f, near ? 1f : 0f, under, CloudMap.reach());
            GL20C.glUniform4f(JOIN.u(7), LIGHT.glow[0], LIGHT.glow[1], LIGHT.glow[2], CloudOptions.shape().curve());
            GL20C.glUniformMatrix4fv(JOIN.u(8), false, inverse);
            var ahead = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
            GL20C.glUniform4f(JOIN.u(9), ahead.x(), ahead.y(), ahead.z(), dh != 0 ? 1f : 0f);
            GL11C.glEnable(GL11C.GL_BLEND);
            GL14C.glBlendFuncSeparate(GL11C.GL_ONE, GL11C.GL_SRC_ALPHA, GL11C.GL_ZERO, GL11C.GL_ONE);
            GpuTimers.begin("atmosphera_clouds_draw");
            GlslPrograms.drawFullscreen();
            GpuTimers.end("atmosphera_clouds_draw");
            GL11C.glDisable(GL11C.GL_BLEND);
        } finally {
            for (int slot = 0; slot <= 5; slot++) {
                bind(slot, 0);
            }
            bind3(2, 0);
            bind3(3, 0);
            saved.restore();
        }
    }

    private static void flat(PostPasses.Context ctx, float base) {
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable() || !FLAT.ready()) {
            return;
        }
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            if (!RenderTargets.bindColorOnly(scene)) {
                return;
            }
            bind(0, CloudMap.fromTexture());
            bind(1, CloudMap.toTexture());
            bind(2, scene.depthTexture());
            GlCalls.useProgram(FLAT.id());
            GL20C.glUniform1i(FLAT.u(0), PostUnits.unit(0));
            GL20C.glUniform1i(FLAT.u(1), PostUnits.unit(1));
            map(FLAT.u(2), FLAT.u(3), base);
            GL20C.glUniform1i(FLAT.u(4), PostUnits.unit(2));
            GL20C.glUniformMatrix4fv(FLAT.u(5), false, GlScratch.mat4(ctx.invViewProjection()));
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glEnable(GL11C.GL_BLEND);
            GL14C.glBlendFuncSeparate(GL11C.GL_ONE, GL11C.GL_SRC_ALPHA, GL11C.GL_ZERO, GL11C.GL_ONE);
            GpuTimers.begin("clouds_flat");
            GlslPrograms.drawFullscreen();
            GpuTimers.end("clouds_flat");
            GL11C.glDisable(GL11C.GL_BLEND);
        } finally {
            for (int slot = 0; slot <= 2; slot++) {
                bind(slot, 0);
            }
            saved.restore();
        }
    }

    /** The map's place, mix and deck for {@link CloudGlsl#MAP}. */
    static void map(int mapLocation, int deckLocation, float base) {
        GL20C.glUniform4f(mapLocation, CloudMap.cameraU(), CloudMap.cameraV(), CloudMap.mix(),
                1f / (CloudBuilder.SIZE * CloudBuilder.CELL));
        GL20C.glUniform4f(deckLocation, base, THICKNESS, CloudMap.reach(), CloudMap.highest());
    }

    static void bind(int slot, int texture) {
        GL13C.glActiveTexture(PostUnits.texture(slot));
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, texture);
    }

    /** Lets a texture repeat along its axes (a target of the library ends at its edges). */
    static void repeat(int texture, boolean across, boolean along) {
        bind(4, texture);
        if (across) {
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
        }
        if (along) {
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL11C.GL_REPEAT);
        }
        bind(4, 0);
    }

    /** This frame's lightning, for a program that draws clouds: its places at uniform {@code first}, its reach after it. */
    static void bolts(PostProgram program, int first) {
        GL20C.glUniform4fv(program.u(first), BOLTS);
        GL20C.glUniform1f(program.u(first + 1), 1f / CloudOptions.links().reach());
    }

    /** The strongest lightning now, for tests. */
    static float flash() {
        return boltsThere ? Math.max(BOLTS[3], BOLTS[7]) : 0f;
    }

    static void bind3(int slot, int texture) {
        GL13C.glActiveTexture(PostUnits.texture(slot));
        GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, texture);
    }

    /** A world was left. */
    public static void forgetLevel() {
        CloudMap.forgetLevel();
        CloudBolts.forget();
    }

    /** Frees everything (shader reload, clouds off, the game closing: then it waits for the thread). */
    public static void release(boolean closing) {
        FLAT.release();
        JOIN.release();
        CloudShade.releasePrograms();
        CloudMirror.releasePrograms();
        CloudDome.releasePrograms();
        releaseTextures(closing);
    }

    private static void releaseTextures(boolean closing) {
        CloudShade.releaseTextures();
        CloudMirror.releaseTextures();
        CloudDome.releaseTextures();
        CloudNoise.release();
        CloudMap.release(closing);
    }
}
