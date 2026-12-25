package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.CameraFluid;
import com.solarbiscuit.atmosphera.lib.client.DevFlags;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHost;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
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

/**
 * Atmosphera's clouds in the world image, at the library's CLOUDS stage after the haze. Still a prototype behind a
 * developer switch ({@code clouds=true} in {@code atmospheralib-dev.properties}; without it nothing is registered).
 * Each frame: the cloud map is kept up ({@link CloudMap}), strips of the sun map and the dome are drawn ({@link CloudDome}),
 * and the dome is laid over the scene. {@code clouds_debug=map} shows the map instead, as a flat sheet at the clouds' height.
 * <p>
 * Other switches: {@code clouds_quality=low|medium|high}, {@code clouds_base} (blocks over the dimension's cloud height).
 * To compare the qualities within one session: {@code clouds_quality=off,low,medium,high} takes them in turn, over and over,
 * each for {@code clouds_hold} seconds (30), and logs every change.
 */
public final class CloudPass {
    /** Blocks the deck's base lies over the dimension's own cloud height (overworld: 192 + 96 = 288). */
    static final float ABOVE_VANILLA = Float.parseFloat(DevFlags.text("clouds_base", "96"));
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

    private static final boolean ON = Boolean.parseBoolean(DevFlags.text("clouds", "false"));
    private static final boolean FLAT_VIEW = "map".equals(DevFlags.text("clouds_debug", ""));
    private static final PostProgram FLAT = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud map view", "Atmosphera cloud map view",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.FLAT,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_Depth", "u_InvViewProj");

    private static final PostProgram COMPOSITE = new PostProgram(Atmosphera.LOGGER, "Atmosphera clouds", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + LodHost.GLSL + CloudGlsl.DOME + CloudGlsl.LOOK + CloudGlsl.COMPOSITE,
            "u_Depth", "u_DomeFrom", "u_DomeTo", "u_DomeAtFrom", "u_DomeAtTo", "u_DomeMix", "u_CloudLight", "u_InvViewProj",
            "u_CloudSunColor", "u_CloudSkyColor", "u_CloudHaze", "u_NearMap",
            "atmos_DhDepth", "u_Forward");
    private static final String[] QUALITIES = DevFlags.text("clouds_quality", "medium").split(",");
    private static final long HOLD = Long.parseLong(DevFlags.text("clouds_hold", "30")) * 1_000_000_000L;
    private static String qualityName = "";
    /** Null: the switch says off. */
    private static CloudDome.Quality quality;
    private static long firstNanos;
    private static final CloudLight LIGHT = new CloudLight();
    private static final float[] PLACE = new float[4];

    private static AtmosFeature feature;
    private static long frame = -1L;
    /** The last frame the clouds were there in, seen or hidden by water round the camera. */
    private static long drawnFrame = -10L;
    private static boolean nearDrawn;
    private static long gameFrame = -10L;
    private static Class<?> effects;
    private static boolean ownClouds;

    private CloudPass() {
    }

    public static void register() {
        if (!ON) {
            return;
        }
        feature = AtmosFeature.builder(Atmosphera.MOD_ID, "clouds").uses(AtmosFeature.Uses.WORLD_PASS).register();
        PostPasses.register(feature, PostPasses.Stage.CLOUDS, -5, "atmosphera_clouds", CloudPass::render);
        MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent e) -> {
            if (e.phase == TickEvent.Phase.START && CloudMap.allocated() && !AtmosClient.stopped()
                    && (!feature.isActive() || quality == null || Minecraft.getInstance().level == null)) {
                release(false);
                Atmosphera.LOGGER.info("[Atmosphera] clouds off: their memory was freed");
            }
        });
    }

    public static boolean registered() {
        return feature != null;
    }

    /** True while these clouds stand in for the game's own, which are then not drawn. Render thread. */
    public static boolean drawing() {
        return feature != null && AtmosClient.frame() - drawnFrame <= 2L;
    }

    /** The game is about to draw its own clouds (0.24.0, for tests: a resource pack may have made them invisible). */
    public static void gameDraws() {
        gameFrame = AtmosClient.frame();
    }

    static boolean gameDrew() {
        return AtmosClient.frame() - gameFrame <= 2L;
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
        return !ownClouds;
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
        pickQuality();
        if (quality == null) {
            return;
        }
        Vec3 camera = ctx.camera();
        if (!CloudMap.update(level, camera.x, camera.z, ctx.partialTick(), CloudClimate.Settings.DEFAULT)) {
            return;
        }
        float base = (float) (level.effects().getCloudHeight() + ABOVE_VANILLA - camera.y);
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

    private static void pickQuality() {
        long now = System.nanoTime();
        if (firstNanos == 0L) {
            firstNanos = now;
        }
        String name = QUALITIES[(int) ((now - firstNanos) / HOLD % QUALITIES.length)];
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
        LIGHT.set(SunSource.dirX(), SunSource.dirY(), SunSource.dirZ(), 0.3, level.getMoonBrightness(), level.getRainLevel(partial), 1f);
        double airX = camera.x - CloudMap.driftX();
        double airZ = camera.z - CloudMap.driftZ();
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glDisable(GL11C.GL_BLEND);
            CloudDome.update(airX, -base, airZ, LIGHT.shade, quality);
            if (!CloudDome.ready() || !COMPOSITE.ready()) {
                return;
            }
            drawnFrame = frame;
            if (CameraFluid.get() != FogType.NONE) {
                return;
            }
            // a pixel's width at distance 1
            float cell = 2f / (Math.max(0.1f, ctx.projection().m11()) * scene.height());
            boolean near = CloudDome.near(airX, -base, airZ, scene.depthTexture(), scene.width(), scene.height(),
                    GlScratch.mat4(ctx.invViewProjection()), cell);
            nearDrawn = near;
            if (!RenderTargets.bindColorOnly(scene)) {
                return;
            }
            GL11C.glViewport(0, 0, scene.width(), scene.height());
            bind(0, scene.depthTexture());
            bind(1, CloudDome.fromTexture());
            bind(2, CloudDome.toTexture());
            GlCalls.useProgram(COMPOSITE.id());
            for (int i = 0; i < 3; i++) {
                GL20C.glUniform1i(COMPOSITE.u(i), PostUnits.unit(i));
            }
            CloudDome.place(false, airX, -base, airZ, PLACE);
            GL20C.glUniform4fv(COMPOSITE.u(3), PLACE);
            CloudDome.place(true, airX, -base, airZ, PLACE);
            GL20C.glUniform4fv(COMPOSITE.u(4), PLACE);
            float under = base > 0f ? base : base + THICKNESS < 0f ? -1f : 0f;
            GL20C.glUniform4f(COMPOSITE.u(5), CloudDome.fade(), near ? 1f : 0f, under, CloudMap.reach());
            bind(3, near ? CloudDome.nearTexture() : 0);
            GL20C.glUniform1i(COMPOSITE.u(11), PostUnits.unit(3));
            int dh = LodHost.depthTexture(frame);
            bind(4, dh);
            GL20C.glUniform1i(COMPOSITE.u(12), PostUnits.unit(4));
            var look = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
            GL20C.glUniform4f(COMPOSITE.u(13), look.x(), look.y(), look.z(), dh != 0 ? 1f : 0f);
            GL20C.glUniform4f(COMPOSITE.u(6), LIGHT.glow[0], LIGHT.glow[1], LIGHT.glow[2], CURVE);
            GL20C.glUniformMatrix4fv(COMPOSITE.u(7), false, GlScratch.mat4(ctx.invViewProjection()));
            GL20C.glUniform4fv(COMPOSITE.u(8), LIGHT.sun);
            GL20C.glUniform4fv(COMPOSITE.u(9), LIGHT.sky);
            GL20C.glUniform1f(COMPOSITE.u(10), 1f / HAZE);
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

    static void bind3(int slot, int texture) {
        GL13C.glActiveTexture(PostUnits.texture(slot));
        GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, texture);
    }

    /** A world was left. */
    public static void forgetLevel() {
        CloudMap.forgetLevel();
    }

    /** Frees everything (shader reload, clouds off, the game closing: then it waits for the thread). */
    public static void release(boolean closing) {
        FLAT.release();
        COMPOSITE.release();
        CloudDome.release();
        CloudNoise.release();
        CloudMap.release(closing);
    }
}
