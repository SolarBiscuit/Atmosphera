package com.solarbiscuit.atmosphera.atmosphera.air;

import com.mojang.blaze3d.systems.RenderSystem;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodFogChain;
import com.solarbiscuit.atmosphera.lib.compat.lod.LodHost;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.world.level.material.FogType;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;

/**
 * Distant haze (0.6.0 "Air"): aerial perspective over the terrain, LOD terrain (NeoVoxy/Voxy in the scene depth,
 * Distant Horizons through the lib's LodHost) and everything else that is not sky. One full-resolution pass at the
 * lib's CLOUDS stage: {@code scene * T + haze * (1 - T)}, with T falling with distance beyond 96
 * blocks (half at 2,600 blocks in clear weather with LODs out to 4,096, farther with a farther view (0.22.0), much nearer in rain),
 * denser low down. The haze color is
 * the drawn sky's horizon in the view's direction (Atmosphera's sky-view table, so it glows towards the sun) mixed with
 * the fog color (the biome's air); without Atmosphera's sky, the fog color. Vanilla's fog still ends the render
 * distance; the haze reaches the far terrain vanilla fog never touches.
 * <p>
 * 0.16.2 (lib 0.12.0 LodHost, LodFogChain): the haze owns the LOD fog while it draws over the LODs, so NeoVoxy's (or
 * DH's) own fog is off and the far LODs are fogged once; it fades to the sky over the last tenth of the LOD reach, so
 * the LOD edge shows no hard line.
 */
public final class HazePass {
    private static AtmosFeature feature;
    /** 0.14.2: the shared post-program holder (AtmospheraLib 0.11.0). */
    private static final com.solarbiscuit.atmosphera.lib.gpu.PostProgram PROGRAM = new com.solarbiscuit.atmosphera.lib.gpu.PostProgram(Atmosphera.LOGGER, "Atmosphera haze", "Atmosphera haze",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + LodHost.GLSL + HazePass.HAZE,
            "u_Depth", "atmos_DhDepth", "u_SkyView", "u_InvViewProj", "u_Haze", "u_Sky", "u_FogCol", "u_Forward", "u_Limit")
            .early(() -> feature != null && feature.isActive());

    /** 0.22.0: whether the haze stretches with the LODs' reach. */
    public enum Reach {
        VIEW("View distance"), FIXED("Fixed");

        private final String label;

        Reach(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return this.label;
        }
    }

    /** The distance at which half the light is lost in clear air, before 0.22.0 for every view distance. */
    private static final float HALF = 2600f;
    /** The LOD reach (blocks) at which the stretched haze is the fixed one: NeoVoxy at 256 chunks. */
    private static final float HALF_AT = 4096f;

    /** 0.22.0: that distance for a LOD reach (0: none or unknown); a shorter view than {@link #HALF_AT} is no hazier than before. */
    static float halfDistance(Reach reach, float lodFar) {
        return reach == Reach.FIXED || !(lodFar > 0f) ? HALF : HALF * Math.max(1f, Math.min(16f, lodFar / HALF_AT));
    }

    /** 0.22.0: the most of the land the haze may hide: the option in clear air, all of it in thick weather. */
    static float limit(float option, float weather) {
        float w = Math.max(0f, Math.min(1f, weather));
        return Math.max(0.05f, Math.min(1f, option + (1f - option) * w));
    }

    private HazePass() {
    }

    static void register(AtmosFeature air) {
        feature = air;
        PostPasses.register(air, PostPasses.Stage.CLOUDS, -10, "atmosphera_haze", HazePass::render);
        // 0.16.2 (NV-2): the haze fogs the LODs itself while it draws, so the LOD host's own fog goes off.
        LodFogChain.register(new LodFogChain.Provider() {
            @Override
            public String id() {
                return "atmosphera:haze";
            }

            @Override
            public String glsl(int base) {
                return "";
            }

            @Override
            public boolean ownsFog() {
                return drawsOverLods();
            }
        });
    }

    /** The checks {@link #render} returns early on that do not change within a frame's draw. */
    private static boolean drawable(Minecraft mc, ClientLevel level) {
        return level != null && !PROGRAM.failed() && AtmospheraConfig.haze.get().floatValue() > 0f
                && !Minecraft.useShaderTransparency()
                && level.effects().skyType() == DimensionSpecialEffects.SkyType.NORMAL
                && com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.NONE;
    }

    /**
     * 0.16.2: whether the haze will cover the LOD terrain this frame (the LOD fog chain's owner test): the haze draws,
     * and on DH the LOD depth option is on and DH's depth is there (NeoVoxy's LODs are in the scene depth).
     */
    private static boolean drawsOverLods() {
        Minecraft mc = Minecraft.getInstance();
        if (feature == null || !feature.isActive() || !drawable(mc, mc.level)) {
            return false;
        }
        long frame = AtmosClient.frame();
        return LodHost.kind(frame) != LodHost.Kind.DH
                || AtmospheraConfig.lodDepth.get() && LodHost.depthTexture(frame) != 0;
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (!drawable(mc, level)) {
            return;
        }
        float amount = AtmospheraConfig.haze.get().floatValue();
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable()) {
            return;
        }
        if (!PROGRAM.ready()) {
            return;
        }
        long frame = AtmosClient.frame();
        FrameUniforms.update(frame);
        float partial = ctx.partialTick();
        float thunder = level.getThunderLevel(partial);
        float rain = Wetness.now(level, partial);
        float whiteout = AirFog.whiteout();
        // Distance (beyond the start) at which half the light is lost.
        float sandFog = AtmospheraConfig.sandFog.get().floatValue();
        float rainHaze = AtmospheraConfig.rainHaze.get().floatValue();
        float lodFar = LodHost.farDistance(frame);
        float clear = halfDistance(AtmospheraConfig.hazeReach.get(), lodFar);
        // 0.22.0: weather closes in to a distance of its own, not to a share of a far view: rain is as thick on every view distance.
        float weather = Math.min(1f, Math.max(Math.max(rain * rainHaze, AirFog.sandstorm(rain) * sandFog), whiteout));
        float base = clear + (Math.min(clear, HALF) - clear) * weather;
        float half = base / Math.max(0.05f, amount * AirFog.hazeScale() * (1f + (AirFog.stormHazeScale(rain) - 1f) * sandFog))
                * Math.max(0.1f, 1f - (0.55f * rain + 0.15f * thunder) * rainHaze) * AirFog.whiteoutDistance(whiteout);
        float limit = limit(AtmospheraConfig.hazeLimit.get().floatValue(), weather);
        int dh = AtmospheraConfig.lodDepth.get() ? LodHost.depthTexture(frame) : 0;
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            if (!RenderTargets.bindColorOnly(scene)) {
                return;
            }
            // 0.18.6 (deep-dive ATMOS-002): the lib's post-pass units 32..34; unit 11 is one vanilla's GlStateManager
            // tracks, so binding there made it skip its next bind of the texture it thought was still on 11.
            bind(0, scene.depthTexture());
            bind(1, dh);
            int lut = SkyPass.horizonLut();
            bind(2, lut);
            GlCalls.useProgram(PROGRAM.id());
            GL20C.glUniform1i(PROGRAM.u(0), com.solarbiscuit.atmosphera.lib.gpu.PostUnits.unit(0));
            GL20C.glUniform1i(PROGRAM.u(1), com.solarbiscuit.atmosphera.lib.gpu.PostUnits.unit(1));
            GL20C.glUniform1i(PROGRAM.u(2), com.solarbiscuit.atmosphera.lib.gpu.PostUnits.unit(2));
            GL20C.glUniformMatrix4fv(PROGRAM.u(3), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
            GL20C.glUniform4f(PROGRAM.u(4), half, 96f, lut != 0 ? 1f : 0f, SkyPass.horizonExposure());
            GL20C.glUniform4f(PROGRAM.u(5), SkyPass.sunAzimuth(), SkyPass.horizonAngle(), (float) ctx.camera().y, dh != 0 ? 1f : 0f);
            float[] fog = RenderSystem.getShaderFogColor();
            GL20C.glUniform4f(PROGRAM.u(6), fog[0], fog[1], fog[2], Math.min(1f, whiteout));
            var look = mc.gameRenderer.getMainCamera().getLookVector();
            GL20C.glUniform4f(PROGRAM.u(7), look.x(), look.y(), look.z(), lodFar);
            GL20C.glUniform1f(PROGRAM.u(8), limit);
            GL11C.glEnable(GL11C.GL_BLEND);
            GL14C.glBlendFuncSeparate(GL11C.GL_ONE, GL11C.GL_SRC_ALPHA, GL11C.GL_ZERO, GL11C.GL_ONE);
            GlslPrograms.drawFullscreen();
            GL11C.glDisable(GL11C.GL_BLEND);
        } finally {
            for (int slot = 0; slot <= 2; slot++) {
                GL13C.glActiveTexture(com.solarbiscuit.atmosphera.lib.gpu.PostUnits.texture(slot));
                GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            }
            saved.restore();
        }
    }

    /** Binds a 2D texture on post-pass slot {@code slot} (unit 32 + slot). */
    private static void bind(int slot, int texture) {
        GL13C.glActiveTexture(com.solarbiscuit.atmosphera.lib.gpu.PostUnits.texture(slot));
        GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, texture);
    }

    /** Frees the program (the lib's shader reload); the next frame rebuilds it. */
    public static void release() {
        PROGRAM.release();
    }

    static final String HAZE = """
            uniform sampler2D u_Depth;
            uniform sampler2D u_SkyView;
            uniform mat4 u_InvViewProj;
            uniform vec4 u_Haze;     // x half distance, y start, z 1 = sky table bound, w exposure
            uniform vec4 u_Sky;      // x sun azimuth, y horizon elevation, z camera y, w 1 = DH depth bound
            uniform vec4 u_FogCol;   // rgb fog color (the biome's air), w whiteout 0..1 (0.20.1)
            uniform vec4 u_Forward;  // xyz camera look direction, w LOD reach (blocks, 0 unknown; 0.16.2)
            uniform float u_Limit;   // the most the haze may hide, 0..1 (0.22.0)
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                float depth = texture(u_Depth, v_Uv).r;
                float dist = 1e9;
                if (depth < 1.0) {
                    vec4 rel = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    dist = length(rel.xyz / rel.w);
                    if (dist < u_Haze.y) {
                        discard; // 0.25.15: land close by, most of the picture, needs nothing of what follows
                    }
                }
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                if (u_Sky.w > 0.5) {
                    float dh = atmos_lodDistance(v_Uv);
                    if (dh < 1e8) {
                        dist = min(dist, dh / max(dot(dir, u_Forward.xyz), 1e-3));
                    }
                }
                if (dist > 1e8 && u_FogCol.w > 0.0) {
                    // 0.20.1: a whiteout hides the sky too, or fogged hills stand pale against a clear one: whole at the
                    // horizon, where it meets the fogged ground, thinner overhead.
                    float cover = u_FogCol.w * mix(0.95, 0.6, smoothstep(0.0, 0.8, dir.y));
                    fragColor = vec4(u_FogCol.rgb * cover, 1.0 - cover);
                    return;
                }
                if (dist > 1e8 || dist < u_Haze.y) {
                    discard;
                }
                // Denser low down: the average height along the ray, a 900-block scale height above the sea.
                float midY = u_Sky.z + dir.y * dist * 0.5;
                float density = exp(-max(midY - 63.0, 0.0) / 900.0);
                // 0.22.0: up to the limit and no further, without a corner: as thick as ever close by, so far mountains keep an outline.
                float T = 1.0 - u_Limit * (1.0 - exp(-0.6931472 * (dist - u_Haze.y) / u_Haze.x * density / u_Limit));
                if (u_Forward.w > 0.0) {
                    // 0.16.2 (NV-3): the LOD terrain's far edge fades into the haze over its last tenth.
                    float flatDist = dist * length(dir.xz);
                    T *= 1.0 - smoothstep(u_Forward.w * 0.9, u_Forward.w, flatDist);
                }
                vec3 haze = u_FogCol.rgb;
                if (u_Haze.z > 0.5) {
                    // The drawn sky just above the horizon, in this azimuth (the sky-view table, tonemapped as drawn).
                    float az = atan(dir.z, dir.x) - u_Sky.x;
                    float lat = clamp((0.035 - u_Sky.y) / 1.5707963, 0.0, 1.0);
                    vec3 lum = textureLod(u_SkyView, vec2(fract(az / 6.2831853), 0.5 + 0.5 * sqrt(lat)), 0.0).rgb;
                    vec3 sky = pow(max(vec3(1.0) - exp(-lum * u_Haze.w), 0.0), vec3(1.0 / 2.2));
                    haze = mix(u_FogCol.rgb, sky, 0.5);
                }
                fragColor = vec4(haze * (1.0 - T), T);
            }
            """;
}
