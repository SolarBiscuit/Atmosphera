package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.CameraFluid;
import com.solarbiscuit.atmosphera.lib.client.DevFlags;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlScratch;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.extensions.IForgeDimensionSpecialEffects;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;

/**
 * Atmosphera's clouds in the world image (0.23.0), at the library's CLOUDS stage after the haze. In 0.23.0 only the cloud
 * map runs, behind a developer switch ({@code clouds=true} in {@code atmospheralib-dev.properties}); with
 * {@code clouds_debug=map} it is shown as a flat sheet at the clouds' height. Without the switch nothing is registered.
 */
public final class CloudPass {
    /** Blocks the deck's base lies over the dimension's own cloud height (overworld: 192 + 96 = 288). */
    static final float ABOVE_VANILLA = 96f;
    /** Blocks from the deck's base to its highest tops. */
    static final float THICKNESS = 224f;
    private static final float FADE = 900f;

    private static final boolean ON = Boolean.parseBoolean(DevFlags.text("clouds", "false"));
    private static final boolean FLAT_VIEW = "map".equals(DevFlags.text("clouds_debug", ""));
    private static final PostProgram FLAT = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud map view", "Atmosphera cloud map view",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.FLAT,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_Depth", "u_InvViewProj");

    private static AtmosFeature feature;
    private static long frame = -1L;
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
                    && (!feature.isActive() || Minecraft.getInstance().level == null)) {
                release(false);
                Atmosphera.LOGGER.info("[Atmosphera] clouds off: their memory was freed");
            }
        });
    }

    public static boolean registered() {
        return feature != null;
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
        Vec3 camera = ctx.camera();
        if (!CloudMap.update(level, camera.x, camera.z, ctx.partialTick(), CloudClimate.Settings.DEFAULT)) {
            return;
        }
        if (FLAT_VIEW && CameraFluid.get() == FogType.NONE) {
            flat(ctx, (float) (level.effects().getCloudHeight() + ABOVE_VANILLA - camera.y));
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
        GL20C.glUniform4f(deckLocation, base, THICKNESS, CloudMap.reach(), 1f / FADE);
    }

    static void bind(int slot, int texture) {
        GL13C.glActiveTexture(PostUnits.texture(slot));
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, texture);
    }

    /** A world was left. */
    public static void forgetLevel() {
        CloudMap.forgetLevel();
    }

    /** Frees everything (shader reload, clouds off, the game closing: then it waits for the thread). */
    public static void release(boolean closing) {
        FLAT.release();
        CloudMap.release(closing);
    }
}
