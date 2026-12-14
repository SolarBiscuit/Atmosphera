package com.solarbiscuit.atmosphera.atmosphera.sky;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.world.SunSource;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.system.MemoryStack;

/**
 * 0.9.0 "Omens": the blood moon on a skybox's moon (Dramatic Skies and other Nuit skies), for when Atmosphera's own sky
 * is off and a skybox draws the moon. Atmosphera cannot reach into the skybox's texture, so it multiplies the sky's
 * colour round the moon's direction by the eclipse's tint: a soft disc, 7 degrees in radius, at the lib's SKY stage
 * (after the skybox, before the terrain). Vanilla's own moon is tinted by {@code LevelRendererMoonMixin} instead, and
 * Atmosphera's moon in its sky program. A feature of its own, so it runs while the sky feature is off; it draws only
 * during an eclipse.
 */
public final class MoonOverlay {
    /** 0.14.2: the shared post-program holder (AtmospheraLib 0.11.0). */
    private static final com.solarbiscuit.atmosphera.lib.gpu.PostProgram PROGRAM = new com.solarbiscuit.atmosphera.lib.gpu.PostProgram(Atmosphera.LOGGER, "Atmosphera moon tint", "Atmosphera moon tint",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + MoonOverlay.TINT_GLSL,
            "u_InvViewProj", "u_Moon", "u_Tint");
    private static final float[] TINT = new float[3];

    private MoonOverlay() {
    }

    public static void register() {
        AtmosFeature feature = AtmosFeature.builder(Atmosphera.MOD_ID, "omens")
                .uses(AtmosFeature.Uses.WORLD_PASS)
                .enabledWhen(() -> AtmospheraConfig.bloodMoon.get())
                .register();
        PostPasses.register(feature, PostPasses.Stage.SKY, 10, "atmosphera_moon_tint", MoonOverlay::render);
    }

    private static void render(PostPasses.Context ctx) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || PROGRAM.failed() || SkyPass.drawn() || !SunSource.fromSkybox()
                || level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) {
            return;
        }
        SkyEvents.ensure(level, ctx.partialTick());
        if (!SkyEvents.discTint(TINT)) {
            return;
        }
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable() || !PROGRAM.ready()) {
            return;
        }
        GlStateSnapshot saved = GlStateSnapshot.save();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!RenderTargets.bindColorOnly(scene)) {
                return;
            }
            GlCalls.useProgram(PROGRAM.id());
            GL20C.glUniformMatrix4fv(PROGRAM.u(0), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
            GL20C.glUniform4f(PROGRAM.u(1), -SunSource.dirX(), -SunSource.dirY(), -SunSource.dirZ(), 0f);
            GL20C.glUniform4f(PROGRAM.u(2), TINT[0], TINT[1], TINT[2], 0f);
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glEnable(GL11C.GL_BLEND);
            // scene * tint.
            GL14C.glBlendFuncSeparate(GL11C.GL_DST_COLOR, GL11C.GL_ZERO, GL11C.GL_ZERO, GL11C.GL_ONE);
            GlslPrograms.drawFullscreen();
            GL11C.glDisable(GL11C.GL_BLEND);
        } finally {
            saved.restore();
        }
    }

    /** Frees the program (the lib's shader reload). */
    public static void release() {
        PROGRAM.release();
    }

    static final String TINT_GLSL = """
            uniform mat4 u_InvViewProj;
            uniform vec4 u_Moon;  // xyz towards the moon
            uniform vec4 u_Tint;  // rgb the eclipse's tint
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                float c = dot(normalize(far.xyz / far.w), u_Moon.xyz);
                // Full within 7 degrees of the moon's centre, gone by 10.
                float mask = smoothstep(0.9848, 0.9925, c);
                if (mask <= 0.0) {
                    discard;
                }
                fragColor = vec4(mix(vec3(1.0), u_Tint.rgb, mask), 1.0);
            }
            """;
}
