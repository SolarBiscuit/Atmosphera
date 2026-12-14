package com.solarbiscuit.atmosphera.atmosphera.cloud;

/**
 * The cloud programs (GLSL 330 core, after the lib's {@code GlslPrograms.header()}). Everything is camera-relative:
 * a sample at {@code p} (blocks from the camera) has world height {@code u_Camera.x + p.y}, and its height above the
 * curved cloud layer adds {@code |p.xz|² / 2R}, so distant clouds sink to the horizon. Noise coordinates come in as
 * per-tile fractions computed in double precision on the CPU, so they never lose precision far from the origin.
 */
final class CloudGlsl {
    private CloudGlsl() {
    }

    /** Shared by the march and the probe: uniforms, the deck intervals and the density field. */
    static final String COMMON = """
            uniform sampler2D u_Depth;
            uniform sampler3D u_Shape;
            uniform sampler3D u_Detail;
            uniform sampler2D u_Weather;
            uniform sampler2D u_LayerTex;  // r cirrus fibres, g cirrus patches, b altocumulus cells, a ripple/patch field
            uniform mat4 u_InvViewProj;
            uniform ivec4 u_Info;      // x divisor, y frame, z steps, w light steps
            uniform vec4 u_Flags;      // x detail, y temporal jitter, z debug view, w DH depth on
            uniform vec4 u_Camera;     // x camera world y, y far distance, z 1/(2R), w haze distance
            uniform vec4 u_Forward;    // xyz camera look direction, w angular size of one low-resolution pixel
            uniform vec4 u_Deck;       // x low base, y low thickness, z coverage, w extinction
            uniform vec4 u_Type;       // x stratiform, y towers, z softness, w detail erosion
            uniform vec4 u_Layers;     // x mid height, y high height, z mid cover, w high cover
            uniform vec4 u_ShapeOff;   // xy shape tile fraction, zw detail tile fraction
            uniform vec4 u_WeatherOff; // xy low, zw high weather offset in tiles (0.17.11: 0..64, was 0..1)
            uniform vec4 u_Scale;      // x 1/shape size, y 1/detail size, z 1/weather size, w 1/high size
            uniform vec4 u_LightDir;   // xyz towards the light (sun or moon)
            uniform vec4 u_LightCol;   // rgb light, w forward scattering
            uniform vec4 u_LightColHigh; // 0.12.0: rgb the light at the altocumulus and cirrus height (sunset lasts longer up there)
            uniform vec4 u_AmbSun;     // 0.12.0: rgb warm light from the sunlit horizon on the sides facing the sun, w golden hour
            uniform vec4 u_AmbTop;     // rgb sky light from above, w ambient strength
            uniform vec4 u_AmbBottom;  // rgb light from below, w powder
            uniform vec4 u_Haze;       // rgb haze colour, w darkening in rain
            uniform vec4 u_Tint;       // rgb tint, w brightness
            uniform vec4 u_March;      // x 1/z near steps, z third octave; 0.8.0: y mammatus strength, w low sun under the deck
            uniform vec4 u_Storm;      // 0.5.0: x storm strength (towers), yz wind direction (xz), w rain shafts
            uniform vec4 u_Flash;      // 0.5.0: xyz lightning flash (camera-relative), w intensity
            uniform vec4 u_RegionOff;  // 0.5.0: xy region map centre minus camera, z 1 / map size, w 1 while valid
            uniform vec4 u_Local;      // 0.5.0: x camera dryness, y camera coldness, z storm features on
            uniform sampler2D u_Region; // r dryness, g coldness, b orographic lift (0.5 = none)
            uniform sampler2D u_SkyHz; // 0.6.5: the sky pass's sky-view table (the horizon's colour by azimuth)
            uniform vec4 u_SkyHzP;     // x sun azimuth, y horizon elevation, z 1 = table bound, w exposure
            uniform vec4 u_Alto;       // 0.8.0: x 1 = the altocumulus is a thin volume, y its depth (blocks), z steps, w extinction
            uniform vec4 u_Life;       // 0.13.0: xy cos, sin of the life cycle's phase, z on, w less life in sheets
            uniform vec4 u_Sub;        // 0.17.8 (AR-15): quarter march: xy this frame's pixel in each 2x2 block, zw the full size (z 0 off)
            uniform vec4 u_Kinds2;     // 0.17.7 (AR-16): x Cumulonimbus on, y the field's sheets kept (Stratus/Nimbostratus), z Stratus on
            uniform vec4 u_Kinds;      // 0.13.0: x stratocumulus share, y convection (towers), z Cumulus switch (0.17.2: 1 on, 0 off, -1 off and the low deck empty), w cirrocumulus cover
            #ifdef ATMOSPHERA_FIELD
            uniform sampler2D u_FieldA; // 0.16.0: the synoptic field (FieldCompose): r coverage, g type, b stratiform, a life
            uniform sampler2D u_FieldB; // 0.16.0: rg wind direction (0.5 = 0), b wind speed (1 = 12 blocks/s), a instability
            uniform vec4 u_FieldOff;   // xy camera minus the targets' centre (drift frame, blocks), z 1 / span, w weight
            uniform vec4 u_FieldRect;  // the field's valid window, blocks from the targets' centre: xy min, zw max
            #endif

            const float ATMOSPHERA_BIG = 1e9;
            // 0.17.15: where the low deck's detail erosion fades out, by each sample's own distance (blocks), and the
            // longest march step. Until 0.17.14 a ray entering the deck beyond 2200 blocks dropped the detail and two
            // thirds of its steps at once: a level line through distant clouds, and steps of about 500 blocks whose
            // per-frame jitter made far cumulus flicker.
            const float ATMOSPHERA_DETAIL_FADE_START = 2600.0;
            const float ATMOSPHERA_DETAIL_FADE_END = 5200.0;
            const float ATMOSPHERA_MAX_STEP = 250.0;

            // The light march's step growth: 4 steps grow 2.2x each (about 190 blocks, the 0.16 HIGH look).
            // 0.17.1 "Billow II": every tier keeps LOW's look and its 4 light steps; MEDIUM and HIGH only march more
            // pixels and steps. The 0.17.0 MEDIUM/HIGH look (slower growth over 6-8 light steps, curl-swirled detail,
            // edge-only erosion, three scattering octaves, sky light shaded by the cloud above) is kept in
            // Atmosphera/archive/0.17.0-cloud-styles-and-billow-look.
            float atmosphera_lightGrowth() {
                // 0.17.5 (AR-14): the same 4 steps reach about 320 blocks (was 190), a tower's depth: its
                // sunlit side shades the side away from the sun.
                return 2.75;
            }

            // 0.17.0: the baked noise is 128³ (shape) and 64³ (detail), twice the computed sizes. 0.17.1: every tier reads
            // one mip level coarser (was LOW only), the old resolution: LOW's look.
            const float ATMOSPHERA_NOISE_BIAS = 1.0;

            // 0.17.5 (AR-14): near clouds read the baked noise at full resolution, easing to one level coarser
            // by about 500 blocks (lod 1); the distance looks as before.
            float atmosphera_noiseBias(float lod) {
                return min(lod, ATMOSPHERA_NOISE_BIAS);
            }

            // How far the light march reaches: 10 blocks first, then growing (the sum of the steps).
            float atmosphera_lightReach() {
                float g = atmosphera_lightGrowth();
                return 10.0 * (pow(g, float(u_Info.w)) - 1.0) / (g - 1.0);
            }

            float atmosphera_remap(float v, float lo, float hi, float nlo, float nhi) {
                return nlo + (v - lo) / max(hi - lo, 1e-5) * (nhi - nlo);
            }

            // Ray parameters t (blocks) where the curved height y(t) = camY + b t + a t^2 is at or below h.
            // x > y means none.
            vec2 atmosphera_below(float h, float a, float b) {
                float c = u_Camera.x - h;
                if (a < 1e-12) {
                    if (abs(b) < 1e-7) {
                        return c <= 0.0 ? vec2(-ATMOSPHERA_BIG, ATMOSPHERA_BIG) : vec2(1.0, 0.0);
                    }
                    float r = -c / b;
                    return b > 0.0 ? vec2(-ATMOSPHERA_BIG, r) : vec2(r, ATMOSPHERA_BIG);
                }
                float disc = b * b - 4.0 * a * c;
                if (disc < 0.0) {
                    return vec2(1.0, 0.0);
                }
                float s = sqrt(disc);
                float q = -0.5 * (b + (b >= 0.0 ? s : -s));
                float r0 = q / a;
                float r1 = abs(q) > 1e-12 ? c / q : r0;
                return vec2(min(r0, r1), max(r0, r1));
            }

            // The first stretch of the ray inside the slab [lo, hi], within [0, tMax]; x >= y when there is none.
            vec2 atmosphera_slab(float lo, float hi, vec3 dir, float tMax) {
                float a = dot(dir.xz, dir.xz) * u_Camera.z;
                float b = dir.y;
                vec2 top = atmosphera_below(hi, a, b);
                if (top.x > top.y) {
                    return vec2(1.0, 0.0);
                }
                vec2 under = atmosphera_below(lo, a, b);
                vec2 seg;
                if (under.x > under.y) {
                    seg = top;
                } else {
                    seg = vec2(top.x, min(top.y, under.x));
                    vec2 segB = vec2(max(top.x, under.y), top.y);
                    vec2 clampedA = vec2(max(seg.x, 0.0), min(seg.y, tMax));
                    if (clampedA.x >= clampedA.y) {
                        seg = segB;
                    }
                }
                return vec2(max(seg.x, 0.0), min(seg.y, tMax));
            }

            // First t > 0 where the curved height crosses h, or -1.
            float atmosphera_plane(float h, vec3 dir) {
                float a = dot(dir.xz, dir.xz) * u_Camera.z;
                vec2 r = atmosphera_below(h, a, dir.y);
                if (r.x > r.y) {
                    return -1.0;
                }
                if (r.x > 0.0 && r.x < ATMOSPHERA_BIG * 0.5) {
                    return r.x;
                }
                return r.y > 0.0 && r.y < ATMOSPHERA_BIG * 0.5 ? r.y : -1.0;
            }

            // 0.5.0: the regional map at camera-relative xz: dryness, coldness, orographic lift (-1..1). Outside the
            // map (or before it is filled) the camera's own values and no lift.
            vec3 atmosphera_region(vec2 xz) {
                if (u_RegionOff.w < 0.5) {
                    return vec3(u_Local.x, u_Local.y, 0.0);
                }
                // 0.6.2: the lookup wanders by up to ~100 blocks with the drifting weather noise, so the map's cells
                // never draw a straight border in the deck.
                vec2 warp = textureLod(u_Weather, xz * u_Scale.z * 0.37 + u_WeatherOff.xy + vec2(0.41, 0.13), 0.0).rg;
                xz += (warp - 0.5) * 200.0;
                vec2 uv = (xz - u_RegionOff.xy) * u_RegionOff.z + 0.5;
                vec2 edge = abs(uv - 0.5) * 2.0;
                float fade = smoothstep(0.8, 1.0, max(edge.x, edge.y));
                vec3 r = textureLod(u_Region, clamp(uv, 0.0, 1.0), 0.0).rgb;
                return mix(vec3(r.xy, r.z * 2.0 - 1.0), vec3(u_Local.x, u_Local.y, 0.0), fade);
            }

            // 0.5.0 cost: the regional values are taken once per ray (the cells are 64 blocks and the field is smooth),
            // and the light march skips the storm extras. Set by the callers; the defaults are the camera's values.
            vec3 atmosphera_rayRegion = vec3(-1.0);
            bool atmosphera_cheap = false;
            // 0.6.2: how much of the last atmosphera_density sample was shelf cloud (0..1). The cheap light march skips
            // the storm extras, so the march shades the shelf itself: it stands in the storm's shadow.
            float atmosphera_shelfShare = 0.0;
            // 0.8.0: whether the last atmosphera_density sample was in a mammatus pouch (x), how low in it (y: 0 at the
            // deck's base, 1 at 40 blocks under it) and how much of a low sun its side of the lobe catches (z).
            vec3 atmosphera_pouch = vec3(0.0);

            // Local coverage (x, 0..1), cloud type (y), local stratiform weight (z) and orographic lift (w) of the low
            // deck at camera-relative xz. The coverage varies smoothly around the deck's mean (0.1.1: no longer a mask
            // that saturates to 1, which made solid layers). 0.5.0: the biome of the place, not only the camera's, sets
            // the amount and kind (the deck's mean already holds the camera's), and terrain rising into the wind adds
            // cloud while its lee side thins it.
            // 0.13.0 "Cloud life": where the last atmosphera_weatherEx sample is in its cloud's life, 0 (dissolved) .. 1
            // (mature); 0.6 is neutral (cell borders, the life cycle off).
            float atmosphera_life = 0.6;
            // 0.17.5 (AR-14): the cloud's own variation at the last weather lookup (weather BA, -1..1);
            // and the top (height fraction) the profile gave the last sample.
            vec2 atmosphera_var = vec2(0.0);
            float atmosphera_top = 1.0;

            #ifdef ATMOSPHERA_FIELD
            // 0.16.1 dev measurement switches (CloudPass.FieldDev, field_ablate in atmospheralib-dev.properties): each
            // takes one part of the field path out, so a smoke batch can say what the field costs. Off in normal use.
            #ifdef ATMOSPHERA_FIELD_DISCARD
            // 0 from a uniform (u_Kinds.z is at most 1; 0.17.2: it was the unused lane, 0), so the field's fetches stay.
            #define ATMOSPHERA_FIELD_KEEP step(2.0, u_Kinds.z)
            #else
            #define ATMOSPHERA_FIELD_KEEP 1.0
            #endif
            // 0.16.0 "Living sky": how much of the last atmosphera_weatherEx sample came from the field (0 analytic,
            // 1 field), and the field's wind for this ray (read once per ray): xy direction, z speed 0..1 (0: none),
            // w (0.16.1) how much the ray's heaped clouds line up in streets (from the instability; was the instability).
            float atmosphera_fieldW = 0.0;
            vec4 atmosphera_rayField = vec4(1.0, 0.0, 0.0, 0.0);
            // 0.16.1: where the current sample is (set per sample by the march, per texel by the shadow map), so
            // atmosphera_weatherEx need not work out the edge fade per call: 0 core (full weight for every lookup round the
            // sample), 1 work it out (the 0.16.0 path; the default for every caller that does not set it), 2 outside (no
            // field for every lookup round the sample). The ray's core ends at atmosphera_tCore and its outside starts at
            // atmosphera_tOut (blocks along the ray; atmosphera_fieldZones).
            int atmosphera_fieldZone = 1;
            float atmosphera_tCore = 0.0;
            float atmosphera_tOut = ATMOSPHERA_BIG;

            // The field's weight at camera-relative xz: its outer 512 blocks (4 cells) fade to the analytic path.
            float atmosphera_fieldFade(vec2 xz) {
                vec2 f = xz + u_FieldOff.xy;
                vec2 d = min(f - u_FieldRect.xy, u_FieldRect.zw - f);
                #ifdef ATMOSPHERA_FIELD_NO_FADE
                return u_FieldOff.w * step(0.0, min(d.x, d.y)) * ATMOSPHERA_FIELD_KEEP;
                #else
                return u_FieldOff.w * smoothstep(0.0, 512.0, min(d.x, d.y)) * ATMOSPHERA_FIELD_KEEP;
                #endif
            }

            vec4 atmosphera_fieldWind(vec2 xz) {
                float fw = atmosphera_fieldFade(xz);
                if (fw <= 0.0) {
                    return vec4(1.0, 0.0, 0.0, 0.0);
                }
                vec4 b = textureLod(u_FieldB, (xz + u_FieldOff.xy) * u_FieldOff.z + 0.5, 0.0);
                vec2 dir = b.xy * 2.0 - 1.0;
                float l = length(dir);
                float speed = b.z * fw;
                // 0.16.1: the street factor is the same for the whole ray: worked out here once, not per sample.
                // Cloud streets need a strong wind over moderately unstable air.
                float street = smoothstep(0.35, 0.7, speed) * smoothstep(0.15, 0.35, b.w) * (1.0 - smoothstep(0.55, 0.8, b.w));
                return vec4(l > 1e-3 ? dir / l : vec2(1.0, 0.0), speed, street);
            }

            // 0.16.1: the ray parameter t at which camera-relative xz = d * t leaves the rectangle lo..hi of the field
            // frame (the camera is at u_FieldOff.xy there), or -1 when the camera is not inside it.
            float atmosphera_boxExit(vec2 lo, vec2 hi, vec2 d) {
                vec2 o = u_FieldOff.xy;
                if (any(lessThan(o, lo)) || any(greaterThan(o, hi))) {
                    return -1.0;
                }
                float tx = d.x > 0.0 ? (hi.x - o.x) / d.x : d.x < 0.0 ? (lo.x - o.x) / d.x : ATMOSPHERA_BIG;
                float tz = d.y > 0.0 ? (hi.y - o.y) / d.y : d.y < 0.0 ? (lo.y - o.y) / d.y : ATMOSPHERA_BIG;
                return min(tx, tz);
            }

            // 0.16.1: whether camera-relative xz lies at least s blocks inside the field's valid window.
            bool atmosphera_fieldInside(vec2 xz, float s) {
                vec2 f = xz + u_FieldOff.xy;
                return all(greaterThanEqual(f, u_FieldRect.xy + s)) && all(lessThanEqual(f, u_FieldRect.zw - s));
            }

            // 0.16.1: the ray's zones (once per ray, after atmosphera_rayField). Every lookup a sample makes lies within m
            // blocks of it (xz): the light march's reach along the light, the towers' lean, a blocky cell, and a margin.
            // So a sample more than 512 + m inside the window has full weight for all of them, and one more than m
            // outside it has none; between the two the fade is worked out per call, as in 0.16.0. The lookups that reach
            // further (anvils, shelf clouds, rain shafts) work it out themselves (they set zone 1). The window is convex,
            // so once a ray leaves the core it never comes back, and once outside it stays outside.
            void atmosphera_fieldZones(vec3 dir) {
                float reach = atmosphera_lightReach();
                float m = reach * length(u_LightDir.xz) + 0.8 * u_Deck.y * atmosphera_rayField.z + 24.0;
                float s = 512.0 + m;
                atmosphera_tCore = max(atmosphera_boxExit(u_FieldRect.xy + s, u_FieldRect.zw - s, dir.xz), 0.0);
                float leave = atmosphera_boxExit(u_FieldRect.xy - m, u_FieldRect.zw + m, dir.xz);
                atmosphera_tOut = leave < 0.0 ? ATMOSPHERA_BIG : leave;
            }
            #endif

            vec4 atmosphera_weatherEx(vec2 xz) {
                #ifdef ATMOSPHERA_FIELD
                // 0.16.0: the field's coverage, type, stratiform weight and life in place of the static weather texture
                // (one fetch for one inside the window; both in its fading rim).
                #ifdef ATMOSPHERA_FIELD_LEGACY
                float fw = atmosphera_fieldFade(xz);
                #else
                // 0.16.1: the sample's zone says the weight without working out the fade (core and outside).
                float fw = atmosphera_fieldZone == 0 ? u_FieldOff.w * ATMOSPHERA_FIELD_KEEP
                        : atmosphera_fieldZone == 2 ? 0.0 : atmosphera_fieldFade(xz);
                #endif
                atmosphera_fieldW = fw;
                #ifdef ATMOSPHERA_FIELD_ONLY
                // Measurement only: no analytic code under the field (the best case for a field that covers the whole
                // cloud distance).
                vec4 fo = textureLod(u_FieldA, (xz + u_FieldOff.xy) * u_FieldOff.z + 0.5, 0.0);
                atmosphera_life = fo.a;
                return vec4(fo.r, fo.g, fo.b * u_Kinds2.y, 0.0);
                #endif
                vec4 fa = vec4(0.0);
                if (fw > 0.0) {
                    fa = textureLod(u_FieldA, (xz + u_FieldOff.xy) * u_FieldOff.z + 0.5, 0.0);
                    if (fw >= 1.0) {
                        atmosphera_life = fa.a;
                        // 0.17.6 (AR-15): the light march keeps the view sample's variation (no fetch per light step).
                        if (!atmosphera_cheap) {
                            atmosphera_var = textureLod(u_Weather, xz * u_Scale.z + u_WeatherOff.xy, 0.0).ba * 2.0 - 1.0;
                        }
                        return vec4(fa.r, fa.g, fa.b * u_Kinds2.y, 0.0);
                    }
                }
                #endif
                vec4 w = textureLod(u_Weather, xz * u_Scale.z + u_WeatherOff.xy, 0.0);
                atmosphera_var = w.ba * 2.0 - 1.0;
                float c = u_Deck.z;
                float strat = u_Type.x;
                float lift = 0.0;
                if (u_Local.z > 0.5) {
                    vec3 reg = atmosphera_rayRegion.x >= 0.0 ? atmosphera_rayRegion : vec3(u_Local.x, u_Local.y, 0.0);
                    c *= (1.0 - 0.55 * reg.x) / max(1.0 - 0.55 * u_Local.x, 0.2);
                    strat = clamp(strat + (reg.y - u_Local.y) * 0.35 * u_Kinds2.z, 0.0, 1.0);
                    lift = reg.z;
                    c = clamp(c + lift * 0.22 * smoothstep(0.05, 0.3, c + 0.1), 0.0, 1.0);
                }
                // The variation fades out towards 0%, so no amount means no clouds.
                float lc = clamp(c + (w.r - 0.5) * 1.3 * smoothstep(0.0, 0.25, c), 0.0, 1.0);
                atmosphera_life = 0.6;
                if (u_Life.z > 0.0) {
                    // 0.13.0: each cloud-sized cell has its own phase (weather B, A as a unit vector); turned by the
                    // world clock it gives the cell's age. The added coverage averages out, so the sky as a whole keeps
                    // its amount. Storm cells live on while it thunders; sheets change less.
                    // 0.17.2 (AR-10): a gentle swell instead of a cloud made and erased: a cosine (half the cycle
                    // growing, half fading, no steep side; 10 minutes each way at 100%) that moves the local coverage
                    // by at most 0.15 (was up to 0.42 and formed in a minute or two) and the life by +-0.25.
                    vec2 pv = w.ba * 2.0 - 1.0;
                    float m = smoothstep(0.3, 0.8, length(pv));
                    float rx = (pv.x * u_Life.x - pv.y * u_Life.y) / max(length(pv), 1e-3);
                    float env = 0.5 + 0.5 * rx * m;
                    float amp = (1.0 - u_Life.w * strat) * (1.0 - 0.7 * u_Storm.x * smoothstep(0.45, 0.75, w.g));
                    lc = clamp(lc + amp * (env - 0.5) * 0.3 * smoothstep(0.0, 0.25, c), 0.0, 1.0);
                    atmosphera_life = mix(0.6, 0.6 + (env - 0.5) * 0.5, amp);
                }
                lc = max(lc, smoothstep(0.9, 1.0, c));
                #ifdef ATMOSPHERA_FIELD
                if (fw > 0.0) {
                    atmosphera_life = mix(atmosphera_life, fa.a, fw);
                    return mix(vec4(lc, w.g, strat, lift), vec4(fa.r, fa.g, fa.b * u_Kinds2.y, 0.0), fw);
                }
                #endif
                return vec4(lc, w.g, strat, lift);
            }

            vec2 atmosphera_weather(vec2 xz) {
                return atmosphera_weatherEx(xz).xy;
            }

            // A position anchored to the drifting low deck (blocks, within 64 weather tiles), for patterns that must not
            // follow the camera (mammatus, rain streaks).
            vec2 atmosphera_lowWorld(vec2 xz) {
                return xz + u_WeatherOff.xy / u_Scale.z;
            }

            // 0.5.0 rain shafts and virga under raining cells: grey curtains below the deck's base, slanted downwind,
            // streaked; only past 64 blocks (vanilla's rain covers the near field).
            float atmosphera_shaft(vec3 p, float h) {
                if (u_Storm.w < 0.02) {
                    return 0.0;
                }
                float below = -h * u_Deck.y;
                float depth = max(u_Deck.x - 63.0, 1.0);
                if (below > depth) {
                    return 0.0;
                }
                vec2 src = p.xz - u_Storm.yz * below * 0.35;
                #ifdef ATMOSPHERA_FIELD
                // 0.16.1: the slant can carry the lookup beyond the sample's zone margin: work the fade out here.
                int zone = atmosphera_fieldZone;
                atmosphera_fieldZone = 1;
                float lc = atmosphera_weatherEx(src).x;
                atmosphera_fieldZone = zone;
                #else
                float lc = atmosphera_weatherEx(src).x;
                #endif
                float cell = smoothstep(0.62, 0.9, lc) * u_Storm.w;
                if (cell < 0.01) {
                    return 0.0;
                }
                vec2 wpos = atmosphera_lowWorld(src);
                float streak = textureLod(u_Detail, vec3(wpos.x / 90.0, (u_Camera.x + p.y) / 900.0, wpos.y / 90.0),
                        ATMOSPHERA_NOISE_BIAS).r;
                // Light rain evaporates on the way down (virga); heavy rain reaches the ground.
                float reach = 1.0 - smoothstep(mix(0.25, 1.4, u_Storm.w), mix(0.5, 1.6, u_Storm.w), below / depth);
                float near = smoothstep(48.0, 96.0, length(p));
                return cell * reach * near * (0.08 + 0.14 * streak);
            }

            // 0.8.0: mammatus. Pouches hang up to 40 blocks under the base of a storm deck: rounded lobes 60 to 130 blocks
            // wide (the layer texture's cells at two sizes, anchored to the drifting deck), most of them round a storm cell's
            // edge. Sets atmosphera_pouch for the march's lighting. u_March.y is their strength: thunder, a few minutes after it,
            // or forced by /atmosphera skyeffect mammatus.
            float atmosphera_mammatus(vec3 p, float h, float lod) {
                float below = -h * u_Deck.y;
                if (below > 40.0) {
                    return 0.0;
                }
                vec4 wx = atmosphera_weatherEx(p.xz);
                float edge = smoothstep(0.2, 0.4, wx.y) * (1.0 - smoothstep(0.6, 0.85, wx.y));
                // 0.10.0: round storm cells only (the 0.4 floor hung pouches under every large cloud), unless forced.
                // u_March.y < 0: forced by /atmosphera skyeffect mammatus (pouches under any big cloud, as before).
                float m = abs(u_March.y) * smoothstep(0.55, 0.85, wx.x) * (u_March.y < 0.0 ? 0.4 + 0.6 * edge : edge);
                if (m < 0.02) {
                    return 0.0;
                }
                // Whole multiples of the weather tile, so the pattern has no seam where the tile wraps.
                vec2 q = p.xz * u_Scale.z + u_WeatherOff.xy + vec2(0.19, 0.71);
                float c1 = textureLod(u_LayerTex, q, lod).b;
                float c2 = textureLod(u_LayerTex, q * 2.0 + vec2(0.4, 0.1), lod).b;
                float depth = 40.0 * m * smoothstep(0.3, 0.85, c1 * 0.78 + c2 * 0.22);
                if (below >= depth) {
                    return 0.0;
                }
                // The side of a lobe towards the light is lit, the far side shaded.
                vec2 toLight = u_LightDir.xz / max(length(u_LightDir.xz), 1e-3);
                float towards = textureLod(u_LayerTex, q + toLight * (14.0 * u_Scale.z), lod).b;
                atmosphera_pouch = vec3(1.0, below / 40.0, clamp(0.55 + (c1 - towards) * 9.0, 0.1, 1.0));
                return smoothstep(0.0, 6.0, depth - below);
            }

            // Vertical profile at height fraction h for a cloud of this type: flat base, rounded top; sheets stay
            // low, storm towers reach the top of the deck.
            float atmosphera_profile(float h, float type) {
                float top = mix(mix(0.32, 0.9, type), 0.65, u_Type.x);
                // 0.13.0: a growing cloud rises, a dying one sinks (life 0.6 neutral). 0.17.2 (AR-10): at most +-10%
                // (the life now stays within 0.3 to 0.9).
                top *= 1.0 + 0.33 * (atmosphera_life - 0.6) * (1.0 - u_Type.x);
                // 0.17.5 (AR-14): neighbouring heaped clouds differ: tops from humilis to congestus (+-30%), and some
                // bases a little higher (up to 7% of the deck). Sheets keep their deck.
                top *= 1.0 + 0.3 * atmosphera_var.x * (1.0 - u_Type.x);
                float base = 0.07 * max(atmosphera_var.y, 0.0) * (1.0 - u_Type.x);
                top = mix(top, 1.0, u_Type.y * smoothstep(0.3, 0.75, type));
                atmosphera_top = top;
                // Sheets keep a flatter top than heaped cumulus.
                float shoulder = mix(0.5, 0.8, u_Type.x);
                return smoothstep(base, base + 0.05, h) * (1.0 - smoothstep(top * shoulder, top, h));
            }

            float atmosphera_heightFrac(vec3 p) {
                return (u_Camera.x + p.y + dot(p.xz, p.xz) * u_Camera.z - u_Deck.x) / u_Deck.y;
            }

            // Cloud density 0..1 at camera-relative p. Cheap where the weather map says clear. 0.17.15: detail is the
            // strength of the detail erosion, 0..1 (was on or off).
            float atmosphera_density(vec3 p, float lod, float detail) {
                atmosphera_shelfShare = 0.0;
                atmosphera_pouch = vec3(0.0);
                float h = atmosphera_heightFrac(p);
                if (h >= 1.0) {
                    return 0.0;
                }
                if (h <= 0.0) {
                    if (atmosphera_cheap) {
                        return 0.0;
                    }
                    float under = atmosphera_shaft(p, h);
                    // 0.8.0: mammatus under the base (it was a faint ripple inside the deck, under the anvil only).
                    // 0.8.4: mammatus have a march of their own (atmosphera_low), not the deck's coarse steps.
                    return under;
                }
                #ifdef ATMOSPHERA_FIELD
                // 0.16.0 wind shaping: towers lean downwind with height (the shear between the base and the top).
                // 0.16.1: without a branch (no wind: z = 0, no lean).
                #ifdef ATMOSPHERA_FIELD_NO_TILT
                vec2 tiltXZ = p.xz;
                #else
                vec2 tiltXZ = p.xz - atmosphera_rayField.xy * (clamp(h, 0.0, 1.0) * u_Deck.y * 0.8 * atmosphera_rayField.z);
                #endif
                vec4 wx = atmosphera_weatherEx(tiltXZ);
                #else
                vec4 wx = atmosphera_weatherEx(p.xz);
                #endif
                // The anvil and shelf lookups below overwrite it.
                vec2 var0 = atmosphera_var;
                vec2 wt = wx.xy;
                float lc = wt.x;
                float strat = wx.z;
                // 0.5.0 storm features where a storm cell stands (towers in thunder). 0.13.0: also where convection builds
                // ahead of a storm (u_Kinds.y): cumulonimbus with anvils before the first thunder, denser at the base.
                float convection = max(u_Storm.x, u_Kinds.y);
                vec2 anvilWind = u_Storm.yz;
                float anvilReach = 900.0;
                #if defined(ATMOSPHERA_FIELD) && !defined(ATMOSPHERA_FIELD_NO_CONVECTION)
                // 0.16.0: congestus and cumulonimbus wherever the field grew them, not only in thunder; their anvils
                // spread with the field's wind, further in a strong one.
                convection = max(convection, atmosphera_fieldW * smoothstep(0.6, 0.85, wt.y) * u_Kinds2.x);
                if (atmosphera_rayField.z > 0.0) {
                    anvilWind = atmosphera_rayField.xy;
                    anvilReach = 900.0 * (0.5 + atmosphera_rayField.z);
                }
                #endif
                float cell = convection * smoothstep(0.45, 0.75, wt.y);
                lc = min(1.0, lc + 0.2 * u_Kinds.y * smoothstep(0.45, 0.75, wt.y));
                float extra = 0.0;
                float shelf = 0.0;
                if (convection > 0.01 && !atmosphera_cheap) {
                    #ifdef ATMOSPHERA_FIELD
                    // 0.16.1: anvil and shelf lookups reach up to 1350 blocks from the sample, beyond its zone margin:
                    // they work the fade out themselves.
                    int zone = atmosphera_fieldZone;
                    atmosphera_fieldZone = 1;
                    #endif
                    if (cell > 0.3 && h > 0.7) {
                        // Anvil: the tower's top spreads under the deck top, sheared downwind into an overhang.
                        float a = smoothstep(0.72, 0.92, h) * cell;
                        vec2 up = atmosphera_weather(p.xz - anvilWind * a * anvilReach);
                        lc = max(lc, clamp(up.x + 0.35 * a, 0.0, 1.0) * smoothstep(0.4, 0.7, up.y + 0.2));
                    }
                    if (u_Storm.x > 0.01 && h < 0.22 && cell < 0.5) {
                        // Shelf cloud: a low dark wedge ahead (downwind) of a storm cell's leading edge.
                        vec2 back = atmosphera_weather(p.xz - u_Storm.yz * 650.0);
                        float storm = u_Storm.x * smoothstep(0.45, 0.75, back.y) * smoothstep(0.5, 0.8, back.x);
                        float wedge = smoothstep(0.02, 0.05, h) * (1.0 - smoothstep(0.08, 0.2, h));
                        // 0.6.2: fades to nothing at the gate (it cut off at half strength: a hard-edged slab).
                        shelf = storm * (1.0 - smoothstep(0.2, 0.5, cell)) * wedge * 0.7;
                    }
                    #ifdef ATMOSPHERA_FIELD
                    atmosphera_fieldZone = zone;
                    #endif
                }
                float extras = max(extra, shelf);
                if (lc < 0.003 && extras <= 0.0) {
                    return 0.0;
                }
                // 0.17.2 (AR-11): with the Cumulus switch off, nothing to draw where there is no sheet or storm cell
                // (saves the noise fetches).
                if (u_Kinds.z <= 0.0 && strat < 0.01 && cell < 0.01 && extras <= 0.0) {
                    return 0.0;
                }
                atmosphera_var = var0;
                float prof = atmosphera_profile(h, wt.y);
                if (cell > 0.01) {
                    // The anvil keeps its full height to the deck top.
                    prof = max(prof, smoothstep(0.72, 0.85, h) * cell * (1.0 - smoothstep(0.97, 1.0, h)));
                }
                if (prof < 0.003 && extras <= 0.0) {
                    return 0.0;
                }
                // 0.17.6 (AR-15): no cloud can form here, so no shape fetch. Heaped cloud is (shape * prof - (1 - lc)) and
                // stratocumulus (at most shape * scProf - (1 - lc)), both 0 for any shape <= 1 when the profile is under
                // 1 - lc; a sheet (strat) or a storm extra still needs the shape.
                float scW = (1.0 - strat) * u_Kinds.x * (1.0 - smoothstep(0.4, 0.7, wt.y));
                float scProf = scW > 0.01 ? smoothstep(0.0, 0.05, h) * (1.0 - smoothstep(0.24, 0.32, h)) : 0.0;
                if (strat <= 0.001 && extras <= 0.0 && max(prof, scProf) <= 1.0 - lc) {
                    return 0.0;
                }
                float yWorld = u_Camera.x + p.y;
                vec4 s = textureLod(u_Shape, vec3(p.x * u_Scale.x + u_ShapeOff.x, yWorld * u_Scale.x,
                        p.z * u_Scale.x + u_ShapeOff.y), lod + atmosphera_noiseBias(lod));
                float fbm = s.g * 0.625 + s.b * 0.25 + s.a * 0.125;
                float shape = clamp(atmosphera_remap(s.r, fbm - 1.0, 1.0, 0.0, 1.0), 0.0, 1.0);
                // Heaped clouds: only shape above (1 - local coverage) survives, so 50% coverage gives separate clouds
                // with clear sky between them; the style's softness widens the edge.
                float cum = clamp((shape * prof - (1.0 - lc)) / max(lc + u_Type.z, 1e-3), 0.0, 1.0) * lc;
                #if defined(ATMOSPHERA_FIELD) && !defined(ATMOSPHERA_FIELD_NO_STREET)
                // 0.16.0 cloud streets: in a strong wind over moderately unstable air, heaped clouds line up in rows
                // along the wind (anchored to the drifting deck). 0.16.1: how much, once per ray (atmosphera_fieldWind).
                float street = atmosphera_rayField.w;
                if (street > 0.01) {
                    vec2 sw = atmosphera_lowWorld(p.xz);
                    // 0.17.4 (AR-10): rows along two fixed bearings 15 degrees apart, crossfaded by where the wind lies
                    // between them. Rows across the wind itself moved by several row widths when the wind turned by a
                    // degree (the phase is the position, thousands of blocks, times the turn): clouds in streets
                    // flickered every few seconds with each gust and keyframe.
                    float sector = atan(atmosphera_rayField.y, atmosphera_rayField.x) * (1.0 / 0.2617994);
                    float s0 = floor(sector);
                    float a0 = s0 * 0.2617994;
                    float a1 = a0 + 0.2617994;
                    float phase = (s.g - 0.5) * 3.0;
                    float row0 = sin(dot(sw, vec2(-sin(a0), cos(a0))) * (6.2831853 / 420.0) + phase);
                    float row1 = sin(dot(sw, vec2(-sin(a1), cos(a1))) * (6.2831853 / 420.0) + phase);
                    float row = 0.5 + 0.5 * mix(row0, row1, smoothstep(0.0, 1.0, sector - s0));
                    cum = min(cum * mix(1.0, smoothstep(0.15, 0.75, row) * 1.25, street), lc);
                }
                #endif
                // 0.13.0: stratocumulus, where the type field is low: broad flat-topped cells in rolls across the wind
                // (cloud streets), softer edged; most after rain, and in cold biomes.
                if (scW > 0.01) {
                    vec2 lw = atmosphera_lowWorld(p.xz);
                    float roll = 0.5 + 0.5 * sin(dot(lw, vec2(-u_Storm.z, u_Storm.y)) * (6.2831853 / 300.0) + (s.g - 0.5) * 4.0);
                    float sc = clamp((mix(shape, s.g, 0.35) * scProf * mix(0.6, 1.0, roll) - (1.0 - lc))
                            / max(lc + u_Type.z + 0.2, 1e-3), 0.0, 1.0) * lc;
                    cum = mix(cum, sc, scW);
                }
                // 0.17.2 (AR-11): the Cumulus switch (u_Kinds.z <= 0 off) takes the heaped clouds away; storm cells keep
                // their towers.
                cum *= mix(max(u_Kinds.z, 0.0), 1.0, smoothstep(0.01, 0.2, cell));
                // Sheets (rain, cold biomes): a thick grey layer whose base undulates with the shape noise and whose
                // density varies in patches, instead of flat discs.
                float sheetBase = smoothstep(0.0, 0.14, h + (shape - 0.5) * 0.18);
                float sheet = sheetBase * prof * smoothstep(0.25, 0.7, shape * 0.6 + lc * 0.4) * lc;
                float base = max(mix(cum, sheet, strat), extra);
                // 0.6.2: the shelf takes the shape noise (it was a smooth slab) and says how much of the sample it is.
                float sh = shelf * smoothstep(0.2, 0.65, shape);
                float d = max(base, sh);
                atmosphera_shelfShare = sh > 0.0 ? clamp((sh - base) / sh * 3.0, 0.0, 1.0) : 0.0;
                if (detail > 0.0 && d > 0.0 && u_Type.w > 0.0) {
                    vec3 dq = vec3(p.x * u_Scale.y + u_ShapeOff.z, yWorld * u_Scale.y, p.z * u_Scale.y + u_ShapeOff.w);
                    vec4 dn = textureLod(u_Detail, dq, atmosphera_noiseBias(lod));
                    float n = dn.r;
                    // 0.17.5 (AR-14): wispy bases, eroded where the Worley cells are (n is high at their
                    // centres); round billowing tops and sides, eroded between the baked round billows at three sizes
                    // (detail GBA). Before, it ran the other way (pitted tops, which read blocky), and turned over only
                    // a third of the way up.
                    float billow = dot(dn.gba, vec3(0.55, 0.3, 0.15));
                    float erode = mix(n, 1.0 - billow, smoothstep(0.03, 0.25, h));
                    // 0.13.0: a dissolving cloud frays (more erosion), a growing one is crisp.
                    float fray = 1.0 + 0.9 * max(0.6 - atmosphera_life, 0.0) - 0.3 * max(atmosphera_life - 0.6, 0.0);
                    #if defined(ATMOSPHERA_FIELD) && !defined(ATMOSPHERA_FIELD_NO_FRAY)
                    // 0.16.0 fractus: a strong wind tears low, shallow clouds.
                    fray *= 1.0 + 0.8 * atmosphera_rayField.z * (1.0 - smoothstep(0.2, 0.5, wt.y))
                            * (1.0 - smoothstep(0.1, 0.4, h));
                    #endif
                    d = clamp(atmosphera_remap(d, erode * u_Type.w * fray * detail, 1.0, 0.0, 1.0), 0.0, 1.0);
                }
                return d;
            }

            // Cirrus: optical thickness at camera-relative xz on the high deck. Fibres are filtered first and
            // thresholded here, so their edges stay smooth at any distance (0.1.1); two samples at different scales and
            // angles keep them from looking like one repeated stripe.
            float atmosphera_cirrus(vec2 xz, float lod) {
                vec2 uv = xz * u_Scale.w + u_WeatherOff.zw;
                float a = textureLod(u_LayerTex, uv, lod).r;
                vec2 uv2 = mat2(0.94, 0.34, -0.34, 0.94) * uv * 1.9 + vec2(0.37, 0.61);
                float b = textureLod(u_LayerTex, uv2, lod + 0.93).r;
                float fibre = a * 0.62 + b * 0.38;
                float field = smoothstep(0.42, 0.72, textureLod(u_LayerTex, uv * 0.31 + vec2(0.13, 0.29), max(lod - 1.7, 0.0)).g);
                return smoothstep(0.52, 0.8, fibre) * field * u_Layers.w;
            }

            // 0.17.11 (AR-17): cirrocumulus, a mackerel sky: closely packed cloudlets of mixed sizes, in ripples that come
            // and go from place to place, in ragged patches that thin out into small grains at the edges (the cover sets
            // the cells' threshold, so a patch frays instead of fading evenly). 0.17.7's version thresholded the cells by
            // a regular wave, which left a grid of separate dots. The rows keep one bearing: rows that follow the wind
            // slide by many widths when it turns (as the cloud streets did until 0.17.4). Each fetch is read at the mip
            // its scale matches. x the amount, y the coarse cells (for the sun-side shading); warped the warped position.
            const mat2 ATMOSPHERA_CC_R1 = mat2(0.9, 0.43, -0.43, 0.9);
            const mat2 ATMOSPHERA_CC_R2 = mat2(0.62, -0.78, 0.78, 0.62);

            vec2 atmosphera_cirrocumulus(vec2 cuv, float clod, out vec2 warped) {
                warped = cuv;
                float env = textureLod(u_LayerTex, cuv * 0.27 + vec2(0.61, 0.07), max(clod - 1.9, 0.0)).g;
                if (env < 0.26) {
                    return vec2(0.0);
                }
                vec4 m = textureLod(u_LayerTex, cuv * 1.7 + vec2(0.37, 0.11), clod + 0.77);
                float cover = smoothstep(0.36, 0.7, env + (m.a - 0.5) * 0.18);
                if (cover < 0.004) {
                    return vec2(0.0);
                }
                vec2 slow = textureLod(u_LayerTex, cuv * 0.45 + vec2(0.17, 0.63), max(clod - 1.1, 0.0)).ag;
                vec2 w = cuv + (slow - 0.5) * 0.16 + (m.ag - 0.5) * 0.03;
                warped = w;
                // The ripples, gone where a row is only a few texels of the sheet's mip (towards the horizon).
                float ripple = sin(dot(w, vec2(0.39, 0.92)) * 150.0 + (m.r - 0.5) * 3.0) * 0.5
                        * (1.0 - smoothstep(2.5, 4.0, clod)) * mix(0.1, 0.32, smoothstep(0.35, 0.65, slow.x * 0.6 + m.g * 0.4));
                float c1 = textureLod(u_LayerTex, ATMOSPHERA_CC_R1 * w * 1.3 + vec2(0.3, 0.8), clod + 0.38).b;
                // The fine octave fades out where its cells shrink under a few pixels (towards the horizon).
                float fineW = 1.0 - smoothstep(1.2, 2.8, clod);
                float c2 = fineW > 0.01
                        ? textureLod(u_LayerTex, ATMOSPHERA_CC_R2 * w * 3.1 + vec2(0.71, 0.19), clod + 1.63).b : 0.0;
                float cells = mix(c1, c1 * 0.62 + c2 * 0.38, fineW) + ripple;
                float edge = mix(0.7, 0.34, cover);
                float pebbles = smoothstep(edge, edge + 0.46, cells);
                // A faint ice veil the cloudlets sit in.
                float amount = (pebbles * mix(0.5, 0.9, cover) + 0.07 * cover * m.r) * smoothstep(0.0, 0.25, cover);
                return vec2(clamp(amount * u_Kinds.w, 0.0, 1.0), c1);
            }

            // Altocumulus (0.1.6): four forms, each over regions of a kilometre or two, blended at the borders, so one
            // sky holds different kinds instead of one repeated pattern. The region field: two very slow values that
            // pick the form, the direction and spacing of rows, and how packed the clumps are.
            vec2 atmosphera_altoRegion(vec2 uv) {
                return vec2(textureLod(u_LayerTex, uv * 0.071 + vec2(0.31, 0.77), 5.0).a,
                        textureLod(u_LayerTex, uv * 0.053 + vec2(0.83, 0.12), 5.0).g);
            }

            // Weights of the forms (sum 1): x floccus (ragged tufts of mixed size), y undulatus (rows), z lacunosus
            // (a thin sheet with round holes), w lenticular (smooth lens-shaped patches).
            vec4 atmosphera_altoWeights(vec2 r) {
                float hiA = smoothstep(0.48, 0.6, r.x);
                float hiB = smoothstep(0.5, 0.62, r.y);
                vec4 w = vec4(hiA * (1.0 - hiB), 1.0 - smoothstep(0.4, 0.52, r.x), hiA * hiB * 0.85,
                        smoothstep(0.58, 0.7, r.y) * (1.0 - smoothstep(0.4, 0.5, r.x)) * 0.8) + 0.01;
                return w / (w.x + w.y + w.z + w.w);
            }

            // The blended form at tile coordinates uv (0..1 cloud), and its albedo (neighbouring clumps differ in
            // brightness and thickness).
            // 0.13.0: the altocumulus redesigned as a smaller cumulus (the four flat forms of 0.1.6 drew stretched streaks
            // and flat discs): the low deck's 3D shape noise at about 100-block cloudlets, five shape tiles per
            // altocumulus tile (0.13.0 tuning: eight, about 60-block cloudlets), with rows where the region is undulatus. 0..1 cloudlet shape at height fraction hf.
            vec4 atmosphera_altoW = vec4(1.0, 0.0, 0.0, 0.0);
            vec2 atmosphera_altoR = vec2(0.5);
            float atmosphera_acCells(vec2 uv, float hf, float lod) {
                vec4 s = textureLod(u_Shape, vec3(uv.x * 8.0, hf * 0.12 + 0.37, uv.y * 8.0), lod + ATMOSPHERA_NOISE_BIAS);
                float fbm = s.g * 0.625 + s.b * 0.25 + s.a * 0.125;
                float shape = clamp(atmosphera_remap(s.r, fbm - 1.0, 1.0, 0.0, 1.0), 0.0, 1.0);
                if (atmosphera_altoW.y > 0.011) {
                    float angle = atmosphera_altoR.x * 2.4 + atmosphera_altoR.y * 1.3;
                    float rows = 0.5 + 0.5 * sin((dot(uv, vec2(cos(angle), sin(angle))) * 30.0 + s.g * 2.0) * 6.2831853);
                    shape *= mix(1.0, 0.5 + 0.5 * rows, atmosphera_altoW.y);
                }
                return shape;
            }

            float atmosphera_altoShape(vec2 uv, float lod, vec2 r, vec4 w, out float albedo) {
                atmosphera_altoR = r;
                atmosphera_altoW = w;
                float s = atmosphera_acCells(uv, 0.35, lod);
                albedo = mix(0.85, 1.1, s);
                return smoothstep(0.42, 0.78, s) * 1.15;
            }

            float atmosphera_alto(vec2 xz, float lod, out vec2 uvOut, out vec2 rOut, out vec4 wOut, out float albedo) {
                vec2 uv = xz * u_Scale.z * 3.0 + u_WeatherOff.xy * 3.0;
                uvOut = uv;
                rOut = atmosphera_altoRegion(uv);
                wOut = atmosphera_altoWeights(rOut);
                float field = smoothstep(0.38, 0.68, textureLod(u_LayerTex, uv * 0.23 + vec2(0.5, 0.17), max(lod - 2.1, 0.0)).a);
                // Some regions sparse, some packed.
                float crowd = mix(0.7, 1.2, rOut.y);
                float shape = atmosphera_altoShape(uv, lod, rOut, wOut, albedo);
                albedo = mix(albedo, 1.0, u_Type.x);
                return mix(shape * field * crowd, field * 0.55, u_Type.x) * u_Layers.z;
            }

            // Mip level of the 512-texel layer texture for a sheet hit at distance t: the pixel's footprint on the
            // sheet (stretched at grazing angles) in texels. Explicit, because the sheets are evaluated in branches.
            float atmosphera_sheetLod(float t, float slope, float tileScale) {
                float footprint = t * u_Forward.w / sqrt(max(slope, 0.02));
                // 0.2.7: half a level sharper: the thin decks no longer pass through the temporal resolve.
                // 0.3.0: a quarter level sharper than the matched level (0.2.7 took half a level, which with the
                // thresholds aliased into stair-steps once magnified); the composite now upsamples them smoothly.
                return max(log2(max(footprint * tileScale * 512.0, 1.0)) - 0.25, 0.0);
            }

            // ---- 0.8.0: the altocumulus as a thin volume (MEDIUM and HIGH). ----
            // The slowly varying fields are taken once per ray (atmosphera_altoVolume sets them): the region that picks the form,
            // the forms' weights, and the amount (the field, how crowded the region is, the deck's cover).
            float atmosphera_altoAmount = 0.0;
            // A per-ray offset that bends the cell lattice (the flat layer warps per sample; per ray it costs one fetch).
            vec2 atmosphera_altoWarp = vec2(0.0);

            // Density 0..1 at tile coordinates uv and height fraction hf (0 the slab's base, 1 its top). A cloudlet's form value
            // is how tall its dome stands: a flat base and a rounded top, with sub-clumps as bumps on it. The same four forms
            // as the flat layer (atmosphera_altoShape), without its thresholded fine octaves: the detail noise frays the edges
            // instead, softly, and the temporal resolve smooths it.
            float atmosphera_altoDensity(vec2 uv, float hf, float lod, bool fine, vec3 world) {
                if (hf <= 0.0 || hf >= 1.0) {
                    return 0.0;
                }
                // 0.13.0: a small cumulus: flat base, rounded top, the amount sets how much of the cell field stands.
                float cov = atmosphera_altoAmount * 0.55;
                float prof = smoothstep(0.0, 0.1, hf) * (1.0 - smoothstep(0.45, 1.0, hf));
                float d = clamp((atmosphera_acCells(uv, hf, lod) * prof - (1.0 - cov)) / max(cov + 0.12, 1e-3), 0.0, 1.0);
                if (fine && d > 0.0) {
                    float n = textureLod(u_Detail, world * u_Scale.y, ATMOSPHERA_NOISE_BIAS).r;
                    // Torn bases, billowing tops, as on the low deck.
                    float erode = mix(1.0 - n, n, clamp(hf * 2.5, 0.0, 1.0));
                    d = clamp(atmosphera_remap(d, erode * 0.5, 1.0, 0.0, 1.0), 0.0, 1.0);
                }
                return d;
            }

            // Optical depth (in blocks of full density) from a point in the slab towards the light: two taps, 16 and 48 blocks
            // along it. A tap above the slab's top is clear sky and costs nothing, so with a high sun only the cloudlet's own
            // thickness shades its base.
            float atmosphera_altoLight(vec2 uv, float hf, float lod) {
                float od = 0.0;
                float hh = hf + u_LightDir.y * 16.0 / u_Alto.y;
                if (hh > 0.0 && hh < 1.0) {
                    od += atmosphera_altoDensity(uv + u_LightDir.xz * (16.0 * u_Scale.z * 3.0), hh, lod + 1.0, false, vec3(0.0)) * 24.0;
                }
                hh = hf + u_LightDir.y * 48.0 / u_Alto.y;
                if (hh > 0.0 && hh < 1.0) {
                    od += atmosphera_altoDensity(uv + u_LightDir.xz * (48.0 * u_Scale.z * 3.0), hh, lod + 1.5, false, vec3(0.0)) * 40.0;
                }
                return od;
            }

            // Optical depth of the low deck from p towards the light, a few growing steps.
            float atmosphera_lightDepth(vec3 p) {
                float od = 0.0;
                float t = 0.0;
                float step = 10.0;
                float growth = atmosphera_lightGrowth();
                for (int i = 0; i < 10; i++) {
                    if (i >= u_Info.w) {
                        break;
                    }
                    t += step;
                    atmosphera_cheap = true;
                    od += atmosphera_density(p + u_LightDir.xyz * t, 1.0, 0.0) * step;
                    atmosphera_cheap = false;
                    // 0.17.6 (AR-15): past this depth every light term is under about 1/500 of the sun's: no more steps.
                    if (od * u_Deck.w > 24.0) {
                        break;
                    }
                    step *= growth;
                }
                return od * u_Deck.w;
            }

            // View direction of a screen uv (camera-relative, normalised).
            vec3 atmosphera_viewDir(vec2 uv) {
                vec4 far = u_InvViewProj * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
                return normalize(far.xyz / far.w);
            }
            """;

    /**
     * The march: low deck volume plus the two thin layers, front to back. Two outputs (MRT). Needs
     * {@code LodHost.GLSL} before it (for {@code atmos_lodDistance}; 0.16.2, was DhBridge's).
     */
    // 0.17.5: String.valueOf makes this a run-time concatenation; as one constant it passed the class file's 64 KB limit.
    static final String MARCH = String.valueOf(COMMON) + """
            in vec2 v_Uv;
            layout(location = 0) out vec4 fragColor;  // low deck: rgb in-scattered light (premultiplied), a transmittance
            layout(location = 1) out vec4 fragDepth;  // x low deck distance (reprojection), y march limit, w all decks' T
            layout(location = 2) out vec4 fragThin;   // 0.2.7: altocumulus + cirrus (no temporal history): rgb, a T


            vec3 atmosphera_ambient(float h) {
                return mix(u_AmbBottom.rgb, u_AmbTop.rgb, clamp(h, 0.0, 1.0)) * u_AmbTop.w;
            }

            vec4 atmosphera_low(vec3 dir, float tMax, float jitter, out float dist) {
                vec2 seg = atmosphera_slab(u_Deck.x, u_Deck.x + u_Deck.y, dir, tMax);
                dist = -1.0;
                // 0.5.0: the regional values for this ray, at the middle of its stretch through the deck.
                atmosphera_rayRegion = u_Local.z > 0.5 && seg.x < seg.y
                        ? atmosphera_region(dir.xz * (0.5 * (seg.x + seg.y))) : vec3(-1.0);
                #ifdef ATMOSPHERA_FIELD
                // 0.16.0: the field's wind for this ray, once, at the same place. 0.16.1: not in the cloud map (water
                // reflections need no wind shaping, and it saves a dependent fetch per ray in that latency-bound pass).
                #if defined(ATMOSPHERA_FIELD_NO_RAYWIND) || (defined(ATMOSPHERA_FIELD_MAP) && !defined(ATMOSPHERA_FIELD_LEGACY))
                atmosphera_rayField = vec4(1.0, 0.0, 0.0, 0.0);
                #else
                atmosphera_rayField = seg.x < seg.y ? atmosphera_fieldWind(dir.xz * (0.5 * (seg.x + seg.y)))
                        : vec4(1.0, 0.0, 0.0, 0.0);
                #endif
                #ifndef ATMOSPHERA_FIELD_LEGACY
                atmosphera_fieldZones(dir);
                #endif
                #endif
                // 0.5.0: rain shafts below the base, in 3 steps of their own (grey, lit by the sky only).
                vec3 shaftLight = vec3(0.0);
                float shaftT = 1.0;
                if (u_Storm.w > 0.02) {
                    vec2 low = atmosphera_slab(63.0, u_Deck.x, dir, tMax);
                    if (low.x < low.y) {
                        float sdt = (low.y - low.x) / 3.0;
                        for (int i = 0; i < 3; i++) {
                            vec3 q = dir * (low.x + sdt * (float(i) + jitter));
                            float sd = atmosphera_shaft(q, atmosphera_heightFrac(q));
                            float tr = exp(-sd * u_Deck.w * sdt);
                            shaftLight += shaftT * (1.0 - tr) * atmosphera_ambient(0.0) * 0.8;
                            shaftT *= tr;
                        }
                    }
                }
                // 0.8.4: mammatus, 4 steps of their own through the 40 blocks under the base (the deck's own steps are tens of
                // blocks apart, which blurred the pouches into the base). Composited with the shafts, in front of the deck.
                if (abs(u_March.y) > 0.01) {
                    vec2 band = atmosphera_slab(u_Deck.x - 40.0, u_Deck.x, dir, tMax);
                    if (band.x < band.y) {
                        float bdt = (band.y - band.x) / 4.0;
                        vec3 pouchLight = vec3(0.0);
                        float pouchT = 1.0;
                        for (int i = 0; i < 4; i++) {
                            vec3 q = dir * (band.x + bdt * (float(i) + jitter));
                            float pd = atmosphera_mammatus(q, atmosphera_heightFrac(q), 1.0);
                            if (pd > 0.0) {
                                vec3 pouch = atmosphera_pouch;
                                // Dark creases, lighter hanging tips; a low sun under the deck lights their sunward sides.
                                float fill = mix(0.3, 1.45, smoothstep(0.05, 0.8, pouch.y)) * mix(0.75, 1.15, pouch.z);
                                // 0.10.0: part of the sky's light from above reaches them too (they were near black).
                                vec3 amb = mix(atmosphera_ambient(0.0), atmosphera_ambient(1.0), 0.4);
                                vec3 ps = (amb * fill + u_LightCol.rgb * (u_March.w * pouch.z * 1.2))
                                        * (1.0 - 0.5 * u_Haze.w);
                                float tr = exp(-pd * u_Deck.w * bdt);
                                pouchLight += pouchT * (1.0 - tr) * ps;
                                pouchT *= tr;
                            }
                        }
                        shaftLight += shaftT * pouchLight;
                        shaftT *= pouchT;
                    }
                }
                // 0.17.2 (AR-11): u_Kinds.z < 0: the Cumulus switch is off and the deck holds nothing else.
                if (seg.x >= seg.y || u_Kinds.z < -0.5) {
                    return vec4(shaftLight, shaftT);
                }
                // 0.17.15: the steps ease from the full count to a third between 1500 and 3500 blocks of entry, and no
                // step is longer than ATMOSPHERA_MAX_STEP (never more steps than the full count).
                float farF = smoothstep(1500.0, 3500.0, seg.x);
                int steps = int(mix(float(u_Info.z), float(max(3, u_Info.z / 3)), farF) + 0.5);
                steps = min(max(steps, int(ceil((seg.y - seg.x) / ATMOSPHERA_MAX_STEP))), max(u_Info.z, 3));
                // 0.2.5: from above the deck the rays cross it at a slant and most of them meet the deck's sunlit
                // top first; two thirds of the steps are enough there (flying over the clouds cost the most).
                if (u_Camera.x > u_Deck.x + u_Deck.y) {
                    steps = max(6, steps * 2 / 3);
                }
                float dt = (seg.y - seg.x) / float(steps);
                // 0.17.10: the noise level once per ray again, from where it enters the deck. 0.17.6 took it per sample
                // from the sample's own distance: no faster in fair weather (measured), and it softened the cumulus
                // a few hundred blocks out.
                // (0.17.15: no far override; it is 2 from 1500 blocks on anyway.)
                float lod = clamp(log2(seg.x / 500.0 + 1.0), 0.0, 2.0);
                bool detailOn = u_Flags.x > 0.5;
                float mu = dot(dir, u_LightDir.xyz);
                // 0.12.0: a wider, lower forward lobe, capped at 6x the even scattering (it was about 27x at the sun, so
                // thin cloud over the sun burned to white), and less of the sun's light added right where the sky has
                // already drawn the sun and its glow behind the cloud.
                // 0.12.1: a weaker forward lobe, capped at 3x the even scattering (6x lit everything within 25 degrees of
                // the sun to white: a white mass over a third of the sky round a low sun).
                float phase = min(mix(0.0795775, 0.45 * atmos_henyeyGreenstein(mu, 0.7) + 0.35 * atmos_henyeyGreenstein(mu, 0.3)
                        + 0.2 * atmos_henyeyGreenstein(mu, -0.25), u_LightCol.w), 0.24);
                // 0.12.1: a gentle cut over the sky's glow round the sun (about 25 degrees), which the cloud's light lands
                // on; the narrow cut right at the sun is gone (behind thick cloud it left a dark disc where the sun is).
                float headroom = 1.0 - 0.2 * u_LightDir.w * smoothstep(0.9, 1.0, mu);
                float sunSide = 0.4 + 0.6 * max(mu, 0.0);
                // 0.12.0: multiple scattering is half even (it was all forward, so looking up at a high sun the whole
                // deck glowed).
                float phaseMulti = mix(0.0795775, atmos_henyeyGreenstein(mu, 0.3), 0.5);
                // 0.2.0 (u_March.z): a third, softer scattering octave lifts deep cumulus cores (hoisted per ray).
                float phase3 = atmos_henyeyGreenstein(mu, 0.15);
                // 0.12.1: the light march reaches about 10 / 80 / 190 blocks (LOW / MEDIUM / HIGH) into a deck up to about
                // 290 deep; the rest of a closed deck above a sample shades it too (a thick overcast was lit as if thin,
                // white straight overhead at noon). Estimated from the sample's own density over the deck left above it
                // along the light, beyond the march's reach; only for a closed deck (broken cumulus are lit from the side).
                float reach = atmosphera_lightReach();
                float slant = 1.0 / max(abs(u_LightDir.y), 0.8);
                // 0.12.1 tuning: broken cumulus too (their bases read white from below, real ones are grey), less than a
                // closed deck and up to about three quarters of the deck's height (heaps end below its top).
                float closedness = smoothstep(0.35, 0.85, u_Deck.z);
                float closed = u_Deck.w * mix(3.5, 4.0, closedness);
                float aboveTop = mix(0.9, 1.0, closedness);
                vec3 light = vec3(0.0);
                float trans = 1.0;
                float distSum = 0.0;
                float weightSum = 0.0;
                float t = seg.x + dt * jitter;
                // 0.2.0 (u_March.x): with the camera in or just under the deck, near steps spaced evenly in 1/t, so
                // the first steps are not hundreds of blocks apart in front of the camera.
                bool disparity = u_March.x > 0.5 && seg.x < 400.0;
                float invN = 1.0 / max(seg.x, 16.0);
                float invF = 1.0 / seg.y;
                int taken = 0;
                for (int i = 0; i < 96; i++) {
                    if (taken >= steps || trans < 0.02 || t > seg.y) {
                        break;
                    }
                    if (disparity) {
                        float k = (float(taken) + jitter) / float(steps);
                        t = 1.0 / (invN - k * (invN - invF));
                        float tNext = 1.0 / max(invN - (k + 1.0 / float(steps)) * (invN - invF), 1e-6);
                        dt = max(min(tNext, seg.y) - t, 0.5);
                    }
                    vec3 p = dir * t;
                    taken++;
                    #if defined(ATMOSPHERA_FIELD) && !defined(ATMOSPHERA_FIELD_LEGACY)
                    // 0.16.1: the sample's zone; its light march below keeps it (within the zone's margin).
                    atmosphera_fieldZone = t < atmosphera_tCore ? 0 : t >= atmosphera_tOut ? 2 : 1;
                    #endif
                    float d = atmosphera_density(p, lod, detailOn
                            ? 1.0 - smoothstep(ATMOSPHERA_DETAIL_FADE_START, ATMOSPHERA_DETAIL_FADE_END, t) : 0.0);
                    if (d > 0.0) {
                        // Read before the light march, which overwrites it.
                        float shade = 1.0 - 0.85 * atmosphera_shelfShare;
                        float topH = atmosphera_top;
                        vec3 pouch = atmosphera_pouch;
                        // 0.12.1 tuning: a closed deck is up to 2.5x as opaque (a thin overcast let the sun's glow through as
                        // a white sheet straight overhead at noon; real overcast hides the sun).
                        float sigma = d * u_Deck.w * (1.0 + 1.5 * closedness);
                        float od = atmosphera_lightDepth(p);
                        float h = atmosphera_heightFrac(p);
                        float extra = closed > 0.0
                                ? d * closed * max((aboveTop - clamp(h, 0.0, 1.0)) * u_Deck.y * slant - reach, 0.0) : 0.0;
                        float beer = exp(-od - extra);
                        float fill = 1.0;
                        if (pouch.x > 0.0) {
                            // Mammatus: no direct light reaches the base of a storm deck from above, but a low sun shines in
                            // under it from the horizon, and the lobes' sunward sides catch it (u_March.w). The sky's light
                            // from below reaches the hanging tips more than the creases between the lobes.
                            beer = max(beer, u_March.w * pouch.z);
                            // 0.8.1: the shape reads by its shading at any sun: creases between the lobes are dark, the
                            // hanging tips catch the light from below and around (as in photographs of mammatus).
                            fill = mix(0.35, 1.5, smoothstep(0.05, 0.8, pouch.y)) * mix(0.75, 1.15, pouch.z);
                        }
                        // 0.17.5 (AR-14): two scattering octaves on every tier from the same optical depth
                        // (each half the energy and half the extinction of the one before, a softer lobe): lit edges,
                        // deeper cores.
                        float multi = exp(-od * 0.5 - extra * 0.5) * 0.5;
                        float third = exp(-od * 0.25 - extra * 0.3) * 0.25 * phase3;
                        // 0.17.5 (AR-14): the sky's light reaches a sample through the cloud above it, so cores
                        // and bases turn blue-grey and tops stay bright, without a sample: the profile's top and this
                        // sample's density.
                        float occlusion = mix(0.35, 1.0, exp(-sigma * max(topH - clamp(h, 0.0, 1.0), 0.0) * u_Deck.y * 0.35));
                        // 0.12.0: powder keeps a third of its darkening towards the sun (it switched off there).
                        float powderSide = max(0.5 - 0.5 * mu, 0.35);
                        float powder = mix(1.0, 1.0 - exp(-od * 2.0 - sigma * 30.0), u_AmbBottom.w * powderSide);
                        // Rain and storms darken the lower part of the deck (0.1.1: an albedo term, no longer a dimmer on
                        // the whole picture, which made rain clouds vanish into the sky).
                        float albedo = mix(1.0 - u_Haze.w, 1.0, clamp(h * 1.4, 0.0, 1.0));
                        vec3 s = (u_LightCol.rgb * (beer * phase + multi * phaseMulti + third) * powder * 12.566 * shade * headroom
                                + atmosphera_ambient(h) * mix(0.55, 1.0, max(h, 0.0)) * mix(1.0, shade, 0.5) * fill * occlusion
                                + u_AmbSun.rgb * sunSide * (1.0 - 0.6 * clamp(h, 0.0, 1.0))) * albedo;
                        if (u_Flash.w > 0.0) {
                            // 0.5.0: lightning lights the cell from within (falls off over a few hundred blocks).
                            vec3 dv = p - u_Flash.xyz;
                            s += vec3(0.85, 0.88, 1.0) * (u_Flash.w * 9.0 / (1.0 + dot(dv, dv) / 122500.0));
                        }
                        float tr = exp(-sigma * dt);
                        float absorbed = trans * (1.0 - tr);
                        light += s * absorbed;
                        distSum += t * absorbed;
                        weightSum += absorbed;
                        trans *= tr;
                    }
                    t += dt;
                }
                #ifdef ATMOSPHERA_FIELD
                atmosphera_fieldZone = 1;
                #endif
                dist = weightSum > 1e-4 ? distSum / weightSum : -1.0;
                // Shafts lie in front of the deck from below it, behind it from above.
                if (u_Camera.x < u_Deck.x) {
                    return vec4(shaftLight + shaftT * light, shaftT * trans);
                }
                return vec4(light + trans * shaftLight, trans * shaftT);
            }

            // 0.8.0: the altocumulus as a thin volume: (rgb light, a transmittance); dist is where its light comes from. A few
            // jittered steps through a slab u_Alto.y blocks deep, lit like the low deck (Beer, a soft second scattering term,
            // powder at the edges, sky light from above and the lighter air below), so each cloudlet has a bright rim, a shaded
            // base and a rounded top. It goes into the low deck's output and through its temporal resolve.
            vec4 atmosphera_altoVolume(vec3 dir, float tMax, float jitter, out float dist) {
                dist = -1.0;
                float depth = u_Alto.y;
                float t0 = atmosphera_plane(u_Layers.x + 0.5 * depth, dir);
                if (t0 < 0.0) {
                    // No crossing of the middle: nothing, unless the camera is inside the layer.
                    if (abs(u_Camera.x - u_Layers.x - 0.5 * depth) > 180.0) {
                        return vec4(0.0, 0.0, 0.0, 1.0);
                    }
                    t0 = 0.0;
                }
                // 0.17.6 (AR-15): nothing of the layer, wherever a region lifts or sinks it (+-120 blocks), lies before
                // the terrain or the distance limit: none of the fetches below.
                vec2 reach = atmosphera_slab(u_Layers.x - 120.0, u_Layers.x + 120.0 + depth, dir, tMax);
                if (reach.x >= reach.y) {
                    return vec4(0.0, 0.0, 0.0, 1.0);
                }
                float tile = u_Scale.z * 3.0;
                vec2 uv0 = (dir * t0).xz * tile + u_WeatherOff.xy * 3.0;
                vec2 r = atmosphera_altoRegion(uv0);
                float slope = max(abs(dir.y + 2.0 * t0 * dot(dir.xz, dir.xz) * u_Camera.z), 0.06);
                float lod = atmosphera_sheetLod(t0, slope, tile);
                float field = smoothstep(0.38, 0.68, textureLod(u_LayerTex, uv0 * 0.23 + vec2(0.5, 0.17), max(lod - 2.1, 0.0)).a);
                atmosphera_altoR = r;
                atmosphera_altoW = atmosphera_altoWeights(r);
                // The amount says where cloudlets stand and how tall (it no longer scales every dome down to its peak): the
                // patch field, how crowded the region is, and the deck's cover.
                atmosphera_altoAmount = clamp(field * mix(0.7, 1.2, r.y) * (0.6 + 0.8 * u_Layers.z), 0.0, 1.0)
                        * step(0.001, u_Layers.z);
                atmosphera_altoWarp = (textureLod(u_LayerTex, uv0 * 2.7 + vec2(0.17, 0.53), lod + 1.4).ar - 0.5) * 0.06;
                float veil = field * 0.55 * u_Layers.z * u_Type.x;
                if (atmosphera_altoAmount < 0.02 && veil < 0.01) {
                    return vec4(0.0, 0.0, 0.0, 1.0);
                }
                // The layer rises and sinks by up to 120 blocks from region to region (as the flat layer does).
                float base = u_Layers.x + clamp((r.x * 0.6 + r.y * 0.4 - 0.5) * 480.0, -120.0, 120.0);
                vec2 seg = atmosphera_slab(base, base + depth, dir, tMax);
                if (seg.x >= seg.y) {
                    return vec4(0.0, 0.0, 0.0, 1.0);
                }
                // 0.8.5: about one step per 10 blocks of path (4 to 10, 6 to 14 on HIGH). A fixed 4 sampled the flat
                // pattern at four far-apart places along slanted rays, which drew the cloudlets as streaks.
                int steps = clamp(int((seg.y - seg.x) / 10.0), int(u_Alto.z), int(u_Alto.z) * 5 / 2);
                float dt = (seg.y - seg.x) / float(steps);
                bool fine = u_Flags.x > 0.5 && seg.x < 1800.0;
                float mu = dot(dir, u_LightDir.xyz);
                // The forward glow is capped: small bright clumps near the sun read as glitter (0.1.3).
                float phase = min(mix(0.0795775, 0.75 * atmos_henyeyGreenstein(mu, 0.55) + 0.25 * atmos_henyeyGreenstein(mu, -0.2), u_LightCol.w), 0.25);
                float phaseMulti = atmos_henyeyGreenstein(mu, 0.3);
                float headroom = 1.0 - 0.2 * u_LightDir.w * smoothstep(0.9, 1.0, mu);
                float albedo = 1.0 - 0.6 * u_Haze.w;
                vec3 light = vec3(0.0);
                float trans = 1.0;
                float distSum = 0.0;
                float weightSum = 0.0;
                for (int i = 0; i < steps; i++) {
                    float t = seg.x + dt * (float(i) + jitter);
                    vec3 p = dir * t;
                    float hf = (u_Camera.x + p.y + dot(p.xz, p.xz) * u_Camera.z - base) / depth;
                    vec2 uv = p.xz * tile + u_WeatherOff.xy * 3.0 + atmosphera_altoWarp;
                    vec3 world = vec3(p.x + u_ShapeOff.z / u_Scale.y, u_Camera.x + p.y, p.z + u_ShapeOff.w / u_Scale.y);
                    float d = atmosphera_altoDensity(uv, hf, lod, fine, world);
                    // In rain the cloudlets melt into a thin even veil (the stratiform weight).
                    d = mix(d, veil * smoothstep(0.0, 0.2, hf) * (1.0 - smoothstep(0.5, 0.85, hf)), u_Type.x);
                    if (d > 0.002) {
                        float od = atmosphera_altoLight(uv, hf, lod) * u_Alto.w;
                        float beer = exp(-od);
                        float multi = exp(-od * 0.25) * 0.5;
                        float sigma = d * u_Alto.w;
                        float powder = mix(1.0, 1.0 - exp(-od * 2.0 - sigma * 30.0), u_AmbBottom.w * (0.5 - 0.5 * mu));
                        vec3 below = mix(u_AmbBottom.rgb, u_AmbTop.rgb, 0.45);
                        // 0.8.4: less sun (the cloudlets read pure white) and shaded bases.
                        vec3 s = (u_LightColHigh.rgb * (beer * phase + multi * phaseMulti) * powder * 12.566 * 0.55 * headroom
                                * mix(0.45, 1.0, hf)
                                + mix(below, u_AmbTop.rgb, hf) * u_AmbTop.w * mix(0.75, 1.0, hf)) * albedo;
                        float tr = exp(-sigma * dt);
                        float absorbed = trans * (1.0 - tr);
                        light += s * absorbed;
                        distSum += t * absorbed;
                        weightSum += absorbed;
                        trans *= tr;
                        if (trans < 0.02) {
                            break;
                        }
                    }
                }
                dist = weightSum > 1e-4 ? distSum / weightSum : -1.0;
                return vec4(light, trans);
            }

            // A thin layer at height h: (rgb light, a transmittance); t is where the ray meets it.
            vec4 atmosphera_sheet(float h, vec3 dir, float tMax, bool cirrus, out float t) {
                t = atmosphera_plane(h, dir);
                if (!cirrus && t > 0.0) {
                    // 0.2.7: the altocumulus layer rises and sinks by up to 120 blocks from region to region; one
                    // refinement of the plane at the height found at the first hit.
                    vec2 r0 = atmosphera_altoRegion((dir * t).xz * u_Scale.z * 3.0 + u_WeatherOff.xy * 3.0);
                    float lift = clamp((r0.x * 0.6 + r0.y * 0.4 - 0.5) * 480.0, -120.0, 120.0);
                    t = atmosphera_plane(h + lift, dir);
                }
                if (t < 0.0 || t > tMax) {
                    return vec4(0.0, 0.0, 0.0, 1.0);
                }
                vec3 p = dir * t;
                float amount;
                float shade = 1.0;
                float altoAlbedo = 1.0;
                float ccAmount = 0.0;
                float ccShade = 1.0;
                // Path length through a thin layer grows at grazing angles (with curvature, roughly).
                float slope = max(abs(dir.y + 2.0 * t * dot(dir.xz, dir.xz) * u_Camera.z), 0.06);
                if (cirrus) {
                    float clod = atmosphera_sheetLod(t, slope, u_Scale.w);
                    // 0.17.7 (AR-16): no cirrus fetches with Cirrus off (the cirrocumulus may still be on).
                    amount = u_Layers.w > 0.0 ? atmosphera_cirrus(p.xz, clod) : 0.0;
                    if (u_Kinds.w > 0.01) {
                        // 0.13.0: cirrocumulus, a mackerel sky. 0.17.7 (AR-17): its own optical depth and lighting
                        // (atmosphera_cirrocumulus), no longer cirrus brightened by max().
                        vec2 cuv = p.xz * u_Scale.w + u_WeatherOff.zw;
                        vec2 ccWarped;
                        vec2 cc = atmosphera_cirrocumulus(cuv, clod, ccWarped);
                        ccAmount = cc.x;
                        if (ccAmount > 0.004) {
                            // Each cloudlet is lit on its sun side and shaded on the far side: its coarse cells a little
                            // towards the sun against here (one fetch).
                            vec2 toLight = u_LightDir.xz / max(length(u_LightDir.xz), 1e-3);
                            float sunward = textureLod(u_LayerTex, ATMOSPHERA_CC_R1 * (ccWarped + toLight * 0.0043) * 1.3
                                    + vec2(0.3, 0.8), clod + 0.38).b;
                            ccShade = clamp(1.0 - (sunward - cc.y) * 2.6, 0.45, 1.3) * mix(1.0, 0.85, u_LightDir.w);
                        }
                    }
                } else {
                    vec2 uv;
                    vec2 region;
                    vec4 forms;
                    float lod = atmosphera_sheetLod(t, slope, u_Scale.z * 3.0);
                    amount = atmosphera_alto(p.xz, lod, uv, region, forms, altoAlbedo);
                    if (amount > 0.003 && u_Type.x < 0.95) {
                        // A clump is lit on its sun side and shaded on the far side: compare with a sample a little
                        // towards the light, so each clump reads as a puff instead of a flat disc.
                        vec2 toLight = u_LightDir.xz / max(length(u_LightDir.xz), 1e-3);
                        float unused;
                        float towards = atmosphera_altoShape(uv + toLight * 0.01, lod, region, forms, unused);
                        float here = atmosphera_altoShape(uv, lod, region, forms, unused);
                        shade = mix(clamp(1.0 - (towards - here) * 2.2, 0.35, 1.3), 1.0, u_Type.x);
                    }
                }
                if (amount < 0.003 && ccAmount < 0.003) {
                    return vec4(0.0, 0.0, 0.0, 1.0);
                }
                float tau = amount * (cirrus ? 0.45 : 1.4) / slope;
                float alpha = 1.0 - exp(-tau);
                float mu = dot(dir, u_LightDir.xyz);
                vec3 s;
                if (cirrus) {
                    // Thin ice: bright, a strong forward lobe near the sun, the sun's own colour at dusk and dawn;
                    // not darkened by the rain below.
                    // 0.12.0: the lobe capped at 4x the even scattering (it was about 41x at the sun), dimmed by its own
                    // depth, less where the sky has drawn the sun behind it; lit by the high clouds' light colour.
                    float phase = min(mix(0.0795775, 0.7 * atmos_henyeyGreenstein(mu, 0.85) + 0.3 * atmos_henyeyGreenstein(mu, 0.2), u_LightCol.w), 0.2);
                    float headroom = 1.0 - 0.2 * u_LightDir.w * smoothstep(0.9, 1.0, mu);
                    s = u_LightColHigh.rgb * phase * 12.566 * 0.95 * exp(-tau * 0.3) * headroom
                            + u_AmbTop.rgb * u_AmbTop.w * 1.05 + u_AmbSun.rgb * 0.6 * (0.4 + 0.6 * max(mu, 0.0));
                    if (ccAmount > 0.003) {
                        // 0.17.7 (AR-17): cirrocumulus, denser than the cirrus, lit like small clouds: a softer forward
                        // lobe, the sun side bright and the far side in the sky's light from below, with its own depth.
                        float tauCC = ccAmount * 1.1 / slope;
                        float phaseCC = min(mix(0.0795775, 0.65 * atmos_henyeyGreenstein(mu, 0.6)
                                + 0.35 * atmos_henyeyGreenstein(mu, -0.2), u_LightCol.w), 0.26);
                        vec3 sCC = u_LightColHigh.rgb * phaseCC * 12.566 * 0.95 * headroom * ccShade
                                * (exp(-tauCC * 0.45) * 0.7 + exp(-tauCC * 0.15) * 0.3)
                                + mix(u_AmbBottom.rgb, u_AmbTop.rgb, clamp(ccShade * 0.7, 0.3, 1.0)) * u_AmbTop.w
                                + u_AmbSun.rgb * 0.7 * (0.4 + 0.6 * max(mu, 0.0)) * clamp(ccShade, 0.5, 1.2);
                        float tauAll = tau + tauCC;
                        s = mix(s, sCC, tauCC / max(tauAll, 1e-5));
                        alpha = 1.0 - exp(-tauAll);
                    }
                } else {
                    // Softer forward glow than cirrus, capped: small bright clumps near the sun read as glitter (0.1.3).
                    float phase = min(mix(0.0795775, 0.75 * atmos_henyeyGreenstein(mu, 0.55) + 0.25 * atmos_henyeyGreenstein(mu, -0.2), u_LightCol.w), 0.25);
                    float albedo = (1.0 - 0.6 * u_Haze.w) * altoAlbedo;
                    s = (u_LightColHigh.rgb * phase * 12.566 * 0.85 * exp(-tau * 0.4) * shade
                            * (1.0 - 0.2 * u_LightDir.w * smoothstep(0.9, 1.0, mu))
                            + u_AmbTop.rgb * u_AmbTop.w * 0.9) * albedo;
                }
                return vec4(s * alpha, 1.0 - alpha);
            }

            // 0.6.5: the colour distance fades the clouds to. It is the colour the terrain's haze uses (HazePass): the fog's,
            // mixed with the drawn sky just above the horizon in this direction. Far clouds, far terrain and the sky's horizon
            // then meet in one colour. Before, the clouds faded to the fog colour alone, and the dark bases of the far deck,
            // stacked edge-on at the horizon, drew a dark line between the sea and the sky.
            vec3 atmosphera_hazeColour(vec3 dir) {
                if (u_SkyHzP.z < 0.5) {
                    return u_Haze.rgb;
                }
                float az = atan(dir.z, dir.x) - u_SkyHzP.x;
                float lat = clamp((0.035 - u_SkyHzP.y) / 1.5707963, 0.0, 1.0);
                vec3 lum = textureLod(u_SkyHz, vec2(fract(az / 6.2831853), 0.5 + 0.5 * sqrt(lat)), 0.0).rgb;
                return mix(u_Haze.rgb, pow(vec3(1.0) - exp(-lum * u_SkyHzP.w), vec3(1.0 / 2.2)), 0.5);
            }

            vec4 atmosphera_haze(vec4 layer, float t, vec3 colour, float dirY) {
                if (t < 0.0) {
                    return layer;
                }
                // A ray near the horizon stays in the dense air low down for its whole length: up to six times the haze
                // on far clouds there (none of it on near ones, so a deck seen level from its own height keeps its shape).
                float level = (1.0 - smoothstep(0.0, 0.06, abs(dirY))) * smoothstep(600.0, 3000.0, t);
                float f = 1.0 - exp(-t / max(u_Camera.w, 1.0) * (1.0 + 5.0 * level));
                layer.rgb = mix(layer.rgb, colour * (1.0 - layer.a), f);
                // 0.10.0: clouds fade out over the last quarter of the cloud distance, and below the horizon while the
                // camera is under the deck (the curved deck met eye level there and drew a flat slab cut off at the
                // distance limit). What shows instead is the sky's horizon colour, the same as the haze.
                float gone = smoothstep(0.75 * u_Camera.y, u_Camera.y, t);
                if (u_Camera.x < u_Deck.x) {
                    gone = max(gone, smoothstep(-0.004, -0.035, dirY));
                }
                layer.rgb *= 1.0 - gone;
                layer.a = mix(layer.a, 1.0, gone);
                return layer;
            }

            // The march limit along dir at screen uv: the scene's depth, and LOD terrain that is not in it.
            float atmosphera_limit(vec2 uv, vec3 dir) {
                float depth = texture(u_Depth, uv).r;
                float tMax = u_Camera.y;
                if (depth < 1.0) {
                    vec4 rel = u_InvViewProj * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    tMax = min(tMax, length(rel.xyz / rel.w));
                }
                if (u_Flags.w > 0.5) {
                    // LOD terrain not in the scene depth (Distant Horizons; compat.lod.LodHost's GLSL, included before this source).
                    float dh = atmos_lodDistance(uv);
                    if (dh < 1e8) {
                        tMax = min(tMax, dh / max(dot(dir, u_Forward.xyz), 1e-3));
                    }
                }
                return tMax;
            }

            void main() {
                // 0.17.8 (AR-15), quarter march (u_Sub.z > 0, MEDIUM and HIGH): each texel of this half-resolution target
                // marches one full-resolution pixel of its 2x2 block, a different one each frame (u_Sub.xy); the resolve
                // rebuilds the rest from earlier frames, the thin decks too (0.17.12; until then they were drawn at the
                // texel's centre and only enlarged, so small cirrocumulus blurred).
                bool quarter = u_Sub.z > 0.0;
                vec2 px = quarter ? vec2(ivec2(gl_FragCoord.xy) * 2) + u_Sub.xy : gl_FragCoord.xy;
                vec2 uv = quarter ? (px + 0.5) / u_Sub.zw : v_Uv;
                vec3 dir = atmosphera_viewDir(uv);
                float tMax = atmosphera_limit(uv, dir);
                float jitter = 0.5;
                if (u_Flags.y > 2.5) {
                    // 0.17.19: test knob cloud_jitter=half (CloudPass.JITTER_TEST): every sample mid-step.
                    jitter = 0.5;
                } else if (u_Flags.y > 1.5) {
                    // 0.17.19: test knob cloud_jitter=fixed: each pixel keeps its own offset, frame after frame.
                    jitter = atmos_ign(px);
                } else if (u_Flags.y > 0.5) {
                    // 0.17.15: with the quarter march a pixel is marched every 4th frame, so the sequence counts its
                    // visits. 0.17.16: the noise pattern itself moves each frame (Jimenez 2014's animated interleaved
                    // gradient noise), no longer the same pattern plus a golden-ratio step: that left slow beats,
                    // coherent over a whole cloud, that pulsed its brightness by about 3 of 255 every second or so.
                    float k = float((quarter ? u_Info.y / 4 : u_Info.y) % 64);
                    jitter = atmos_ign(px + 5.588238 * k);
                }

                float tLow;
                vec4 low = atmosphera_low(dir, tMax, jitter, tLow);
                float tMid = -1.0;
                float tHigh = -1.0;
                vec3 hazeCol = atmosphera_hazeColour(dir);
                low = atmosphera_haze(low, tLow, hazeCol, dir.y);
                vec4 mid = vec4(0.0, 0.0, 0.0, 1.0);
                // 0.17.6 (AR-15): from below the low deck's top every ray meets the low deck before the higher ones; where
                // it lets through under 1% they cannot show, so they are not marched.
                bool underLow = u_Camera.x < u_Deck.x + u_Deck.y;
                bool hidden = underLow && low.a < 0.01;
                if (u_Layers.z > 0.0 && !hidden) {
                    if (u_Alto.x > 0.5) {
                        // 0.8.0: the altocumulus is a thin volume. It joins the low deck's output, in their order along the
                        // ray, so it shares the temporal resolve; the distance for reprojection is weighted by what each adds.
                        float tAlto;
                        vec4 alto = atmosphera_haze(atmosphera_altoVolume(dir, tMax, jitter, tAlto), tAlto, hazeCol, dir.y);
                        bool altoFirst = tAlto >= 0.0 && (tLow < 0.0 || tAlto < tLow);
                        vec4 front = altoFirst ? alto : low;
                        vec4 back = altoFirst ? low : alto;
                        float wFront = 1.0 - front.a;
                        float wBack = front.a * (1.0 - back.a);
                        float tFront = altoFirst ? tAlto : tLow;
                        float tBack = altoFirst ? tLow : tAlto;
                        low = vec4(front.rgb + front.a * back.rgb, front.a * back.a);
                        tLow = wFront + wBack > 1e-4 ? (max(tFront, 0.0) * wFront + max(tBack, 0.0) * wBack) / (wFront + wBack) : -1.0;
                    } else {
                        mid = atmosphera_haze(atmosphera_sheet(u_Layers.x, dir, tMax, false, tMid), tMid, hazeCol, dir.y);
                    }
                }
                vec4 high = (u_Layers.w > 0.0 || u_Kinds.w > 0.0) && !(underLow && low.a * mid.a < 0.01)
                        ? atmosphera_sheet(u_Layers.y, dir, tMax, true, tHigh) : vec4(0.0, 0.0, 0.0, 1.0);
                high = atmosphera_haze(high, tHigh, hazeCol, dir.y);

                // 0.2.7: the thin decks go to their own target, outside the temporal resolve (they are analytic, with no
                // noise to accumulate, and reprojecting them by the low deck's distance smeared them in motion). The
                // composite puts them behind the low deck, or in front of it when the camera is above the mid deck.
                vec4 b = mid;
                vec4 c = high;
                if (tHigh >= 0.0 && (tMid < 0.0 || tHigh < tMid)) {
                    b = high;
                    c = mid;
                }
                vec4 thin = vec4(b.rgb + b.a * c.rgb, b.a * c.a);
                vec3 grade = u_Tint.rgb * u_Tint.w;
                vec3 light = low.rgb * grade;
                float trans = low.a;
                thin.rgb *= grade;
                float dist = tLow > 0.0 && low.a < 0.98 ? tLow : tMax;
                // 0.17.12: the nearer thin deck's distance, for the quarter march's reconstruction (where its plane is, also
                // where it holds no cloud: a neighbouring pixel's history may).
                float tThin = tHigh >= 0.0 && tMid >= 0.0 ? min(tHigh, tMid) : max(tHigh, tMid);
                if (u_Flags.z > 0.5) {
                    int view = int(u_Flags.z + 0.5);
                    if (view == 1) {
                        light = vec3(1.0 - trans * thin.a);
                    } else if (view == 2) {
                        light = vec3(tMax / u_Camera.y);
                    } else {
                        vec2 seg = atmosphera_slab(u_Deck.x, u_Deck.x + u_Deck.y, dir, tMax);
                        light = seg.x < seg.y ? vec3(atmosphera_weather(dir.xz * seg.x).x) : vec3(0.0, 0.0, 0.2);
                    }
                    trans = 0.0;
                    thin = vec4(0.0, 0.0, 0.0, 1.0);
                }
                fragThin = thin;
                fragColor = vec4(light, trans);
                fragDepth = vec4(dist, tMax, tThin > 0.0 ? tThin : tMax, trans * thin.a);
            }
            """;

    /** Temporal resolve: this frame's (jittered) march blended with last frame's, reprojected by cloud distance. */
    /**
     * 0.4.0 "Mirror": the clouds along the directions of the sky-view map (the lib's SkyView layout: u world azimuth,
     * v = sqrt(elevation / (pi / 2))), a few rows a frame. The march's own functions, few steps, no depth limit; one
     * output: premultiplied light and transmittance of all decks, in their order along the view.
     */
    static final String MAP = MARCH.substring(0, MARCH.lastIndexOf("void main() {")) + """
            uniform vec4 u_Probe0;     // x 1 when the camera is above the altocumulus

            void main() {
                float az = (v_Uv.x - 0.5) * 6.2831853;
                float el = v_Uv.y * v_Uv.y * 1.5707963;
                vec3 dir = vec3(cos(el) * cos(az), sin(el), cos(el) * sin(az));
                float tMax = u_Camera.y;
                float tLow;
                vec4 low = atmosphera_low(dir, tMax, 0.5, tLow);
                float tMid = -1.0;
                float tHigh = -1.0;
                vec4 mid = u_Layers.z > 0.0 ? atmosphera_sheet(u_Layers.x, dir, tMax, false, tMid) : vec4(0.0, 0.0, 0.0, 1.0);
                vec4 high = u_Layers.w > 0.0 || u_Kinds.w > 0.0 ? atmosphera_sheet(u_Layers.y, dir, tMax, true, tHigh)
                        : vec4(0.0, 0.0, 0.0, 1.0);
                vec3 hazeCol = atmosphera_hazeColour(dir);
                low = atmosphera_haze(low, tLow, hazeCol, dir.y);
                mid = atmosphera_haze(mid, tMid, hazeCol, dir.y);
                high = atmosphera_haze(high, tHigh, hazeCol, dir.y);
                vec4 b = mid;
                vec4 c = high;
                if (tHigh >= 0.0 && (tMid < 0.0 || tHigh < tMid)) {
                    b = high;
                    c = mid;
                }
                vec4 thin = vec4(b.rgb + b.a * c.rgb, b.a * c.a);
                vec3 grade = u_Tint.rgb * u_Tint.w;
                low.rgb *= grade;
                thin.rgb *= grade;
                // u_Probe0.x: 1 when the camera is above the altocumulus (the thin decks in front of the low deck).
                fragColor = u_Probe0.x > 0.5 ? vec4(thin.rgb + thin.a * low.rgb, thin.a * low.a)
                        : vec4(low.rgb + low.a * thin.rgb, low.a * thin.a);
            }
            """;

    static final String RESOLVE = """
            uniform sampler2D u_Low;
            uniform sampler2D u_LowDepth;
            uniform sampler2D u_History;
            uniform mat4 u_InvViewProj;
            uniform ivec4 u_Info;   // x history valid
            in vec2 v_Uv;
            out vec4 fragColor;
            """ + "%REPROJECT%" + """
            void main() {
                ivec2 px = ivec2(gl_FragCoord.xy);
                ivec2 size = textureSize(u_Low, 0);
                vec4 c = texelFetch(u_Low, px, 0);
                if (u_Info.x == 0) {
                    fragColor = c;
                    return;
                }
                // 0.1.4: the clamp box only takes neighbours that march to about the same limit (same side of a
                // silhouette). With every neighbour in it, sky texels next to a tree or ridge accepted the tree texels'
                // cloud-free history while the camera moved, and a 1-2 px band of thinner cloud (brighter sky) followed
                // every outline against the sky. Edge texels also keep less history.
                float limit = log(max(texelFetch(u_LowDepth, px, 0).y, 0.05));
                bool edge = false;
                vec4 lo = c;
                vec4 hi = c;
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        ivec2 q = clamp(px + ivec2(x, y), ivec2(0), size - 1);
                        if (abs(log(max(texelFetch(u_LowDepth, q, 0).y, 0.05)) - limit) > 0.15) {
                            edge = true;
                            continue;
                        }
                        vec4 n = texelFetch(u_Low, q, 0);
                        lo = min(lo, n);
                        hi = max(hi, n);
                    }
                }
                vec4 spread = (hi - lo) * 0.25;
                lo -= spread;
                hi += spread;
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                float dist = texelFetch(u_LowDepth, px, 0).x;
                vec2 prev = atmos_reproject(dir * max(dist, 1.0), 0.0);
                if (any(lessThan(prev, vec2(0.0))) || any(greaterThan(prev, vec2(1.0)))) {
                    fragColor = c;
                    return;
                }
                vec4 h = clamp(texture(u_History, prev), lo, hi);
                fragColor = mix(c, h, edge ? 0.5 : 0.88);
            }
            """;

    /**
     * 0.17.8 (AR-15), quarter march: the full-resolution clouds from a half-resolution march that took one pixel of each
     * 2x2 block this frame (u_Info.yz). That pixel blends its new value into its history; the other three keep their
     * reprojected history, clipped to the new neighbourhood's spread (mean +- 1.25 sigma, so a cloud that moved or
     * changed does not leave a ghost); with no history, the half-resolution march upsampled. Three outputs: the clouds
     * (the next frame's history), the depth target at full resolution (for the composite and other mods), and since
     * 0.17.12 the thin decks, rebuilt the same way with a history and a distance of their own. They have no march noise,
     * so a fresh pixel counts for more, the range is wider (grains finer than the march's grid survive) and the history
     * is read with a sharp filter (a bilinear read every frame would soften them again in motion).
     */
    static final String RECON = """
            uniform sampler2D u_Low;
            uniform sampler2D u_LowDepth;
            uniform sampler2D u_History;
            uniform mat4 u_InvViewProj;
            uniform ivec4 u_Info;   // x history valid, yz this frame's pixel in each 2x2 block
            uniform sampler2D u_Thin;         // this frame's thin decks (half resolution)
            uniform sampler2D u_ThinHistory;  // last frame's, full resolution
            in vec2 v_Uv;
            layout(location = 0) out vec4 fragColor;
            layout(location = 1) out vec4 fragDepth;
            layout(location = 2) out vec4 fragThin;
            """ + "%REPROJECT%" + """
            // Catmull-Rom from five bilinear taps (the corners left out).
            vec4 atmosphera_sharp(sampler2D tex, vec2 uv) {
                vec2 size = vec2(textureSize(tex, 0));
                vec2 st = uv * size;
                vec2 c = floor(st - 0.5) + 0.5;
                vec2 f = st - c;
                vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
                vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
                vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
                vec2 w3 = f * f * (-0.5 + 0.5 * f);
                vec2 w12 = w1 + w2;
                vec2 t0 = (c - 1.0) / size;
                vec2 t3 = (c + 2.0) / size;
                vec2 t12 = (c + w2 / w12) / size;
                vec4 sum = textureLod(tex, t12, 0.0) * (w12.x * w12.y)
                        + textureLod(tex, vec2(t0.x, t12.y), 0.0) * (w0.x * w12.y)
                        + textureLod(tex, vec2(t3.x, t12.y), 0.0) * (w3.x * w12.y)
                        + textureLod(tex, vec2(t12.x, t0.y), 0.0) * (w12.x * w0.y)
                        + textureLod(tex, vec2(t12.x, t3.y), 0.0) * (w12.x * w3.y);
                return sum / (w12.x * w12.y + (w0.x + w3.x) * w12.y + w12.x * (w0.y + w3.y));
            }

            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                ivec2 size = textureSize(u_Low, 0);
                ivec2 o = u_Info.yz;
                ivec2 h = clamp(ivec2(floor(vec2(p - o) * 0.5)), ivec2(0), size - 1);
                bool fresh = all(equal(p, h * 2 + o));
                vec4 cur = texelFetch(u_Low, h, 0);
                vec4 dep = texelFetch(u_LowDepth, h, 0);
                vec4 curT = texelFetch(u_Thin, h, 0);
                fragDepth = vec4(dep.xy, 0.0, dep.w);
                // This pixel's place in this frame's grid (texel h's centre is pixel 2h + o).
                vec2 hc = (vec2(p - o) * 0.5 + 0.5) / vec2(size);
                // Neighbours marching to about the same limit only (the same side of a silhouette, as the resolve).
                float limit = log(max(dep.y, 0.05));
                bool edge = false;
                vec4 m1 = vec4(0.0);
                vec4 m2 = vec4(0.0);
                vec4 t1 = vec4(0.0);
                vec4 t2 = vec4(0.0);
                float n = 0.0;
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        ivec2 q = clamp(h + ivec2(x, y), ivec2(0), size - 1);
                        if (abs(log(max(texelFetch(u_LowDepth, q, 0).y, 0.05)) - limit) > 0.15) {
                            edge = true;
                            continue;
                        }
                        vec4 v = texelFetch(u_Low, q, 0);
                        m1 += v;
                        m2 += v * v;
                        vec4 t = texelFetch(u_Thin, q, 0);
                        t1 += t;
                        t2 += t * t;
                        n += 1.0;
                    }
                }
                // Off an edge the smooth upsample; on one the texel itself (blending across it mixes sky and terrain).
                vec4 spatial = edge ? cur : textureLod(u_Low, hc, 0.0);
                vec4 here = fresh ? cur : spatial;
                vec4 hereT = fresh || edge ? curT : textureLod(u_Thin, hc, 0.0);
                fragThin = hereT;
                if (u_Info.x == 0) {
                    fragColor = here;
                    return;
                }
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                vec2 prev = atmos_reproject(dir * max(dep.x, 1.0), 0.0);
                // 0.17.15: how far this pixel moved on screen since last frame (full-resolution pixels). Where it is
                // still, the history is clipped to a wider range and a fresh march counts for less: clipped tightly to
                // one frame's single-sample neighbourhood, the history followed the march's noise, and the clouds
                // strobed. In motion the tight clip and the old weight stay, so turning leaves no ghosts.
                float still = 1.0 - smoothstep(0.25, 1.5, length((prev - v_Uv) * vec2(size * 2)));
                vec4 mean = m1 / max(n, 1.0);
                vec4 sigma = sqrt(max(m2 / max(n, 1.0) - mean * mean, vec4(0.0)));
                float clip = mix(1.25, 2.0, still);
                vec4 lo = min(mean - sigma * clip - 0.004, here);
                vec4 hi = max(mean + sigma * clip + 0.004, here);
                vec4 meanT = t1 / max(n, 1.0);
                // No thin cloud in any neighbour: nothing to rebuild (hereT is empty).
                if (meanT.a < 0.9995) {
                    vec2 prevT = atmos_reproject(dir * max(dep.z, 1.0), 0.0);
                    if (all(greaterThanEqual(prevT, vec2(0.0))) && all(lessThanEqual(prevT, vec2(1.0)))) {
                        vec4 sigmaT = sqrt(max(t2 / max(n, 1.0) - meanT * meanT, vec4(0.0)));
                        vec4 loT = min(meanT - sigmaT * 2.0 - 0.002, hereT);
                        vec4 hiT = max(meanT + sigmaT * 2.0 + 0.002, hereT);
                        vec4 histT = clamp(clamp(atmosphera_sharp(u_ThinHistory, prevT), loT, hiT),
                                vec4(0.0), vec4(65000.0, 65000.0, 65000.0, 1.0));
                        fragThin = fresh ? mix(histT, curT, 0.6) : (edge ? mix(histT, hereT, 0.5) : histT);
                    }
                }
                if (any(lessThan(prev, vec2(0.0))) || any(greaterThan(prev, vec2(1.0)))) {
                    fragColor = here;
                    return;
                }
                vec4 hist = clamp(texture(u_History, prev), lo, hi);
                fragColor = fresh ? mix(hist, cur, edge ? 0.6 : mix(0.3, 0.15, still)) : (edge ? mix(hist, here, 0.5) : hist);
            }
            """;

    /** Full-resolution composite: depth-aware upsample of the clouds over the scene (blend ONE, SRC_ALPHA). */
    static final String COMPOSITE = """
            uniform sampler2D u_Clouds;
            uniform sampler2D u_Thin;
            uniform sampler2D u_LowDepth;
            uniform sampler2D u_Depth;
            uniform mat4 u_InvViewProj;
            uniform vec4 u_Params;   // x far distance, y debug view, z 1 when the thin decks are in front of the low deck
            in vec2 v_Uv;
            out vec4 fragColor;

            // 0.3.0: cubic B-spline upsample from four bilinear taps, for the thin decks. Their thresholded shapes,
            // magnified bilinearly from the march resolution, showed stair-steps along every edge.
            vec4 atmosphera_bspline(sampler2D tex, vec2 uv) {
                vec2 size = vec2(textureSize(tex, 0));
                vec2 st = uv * size - 0.5;
                vec2 i = floor(st);
                vec2 f = st - i;
                vec2 f2 = f * f;
                vec2 f3 = f2 * f;
                vec2 w0 = (1.0 - 3.0 * f + 3.0 * f2 - f3) / 6.0;
                vec2 w1 = (4.0 - 6.0 * f2 + 3.0 * f3) / 6.0;
                vec2 w2 = (1.0 + 3.0 * f + 3.0 * f2 - 3.0 * f3) / 6.0;
                vec2 w3 = f3 / 6.0;
                vec2 g0 = w0 + w1;
                vec2 g1 = w2 + w3;
                vec2 h0 = (i - 0.5 + w1 / g0) / size;
                vec2 h1 = (i + 1.5 + w3 / g1) / size;
                return g0.y * (g0.x * textureLod(tex, h0, 0.0) + g1.x * textureLod(tex, vec2(h1.x, h0.y), 0.0))
                        + g1.y * (g0.x * textureLod(tex, vec2(h0.x, h1.y), 0.0) + g1.x * textureLod(tex, h1, 0.0));
            }

            // 0.12.0: the roll-off works on brightness and keeps the hue, from 0.6 up to at most 0.95: a bright deck keeps its
            // shading instead of every channel flattening to pure white (an overcast sky at noon read as a white sheet).
            vec3 atmosphera_shoulder(vec3 c) {
                float l = max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1e-5);
                if (l <= 0.6) {
                    return c;
                }
                float rolled = 0.6 + 0.35 * (1.0 - exp(-(l - 0.6) / 0.35));
                return min(c * (rolled / l), vec3(1.0));
            }

            void main() {
                ivec2 size = textureSize(u_Clouds, 0);
                vec2 st = v_Uv * vec2(size) - 0.5;
                ivec2 i0 = ivec2(floor(st));
                vec2 f = fract(st);
                ivec2 p00 = clamp(i0, ivec2(0), size - 1);
                ivec2 p10 = clamp(i0 + ivec2(1, 0), ivec2(0), size - 1);
                ivec2 p01 = clamp(i0 + ivec2(0, 1), ivec2(0), size - 1);
                ivec2 p11 = clamp(i0 + ivec2(1, 1), ivec2(0), size - 1);
                bool debug = u_Params.y > 0.5;
                // 0.2.4 fast path 1 (one bilinear fetch since 0.2.5): no cloud in any of the four taps (most terrain,
                // clear sky): nothing to blend.
                vec4 bilinear = textureLod(u_Clouds, v_Uv, 0.0);
                vec4 thinBilinear = textureLod(u_Thin, v_Uv, 0.0);
                if (!debug && bilinear.a > 0.998 && max(bilinear.r, max(bilinear.g, bilinear.b)) < 0.002
                        && thinBilinear.a > 0.998 && max(thinBilinear.r, max(thinBilinear.g, thinBilinear.b)) < 0.002) {
                    discard;
                }
                vec2 ld00 = texelFetch(u_LowDepth, p00, 0).xy;
                vec2 ld10 = texelFetch(u_LowDepth, p10, 0).xy;
                vec2 ld01 = texelFetch(u_LowDepth, p01, 0).xy;
                vec2 ld11 = texelFetch(u_LowDepth, p11, 0).xy;
                vec4 limits = vec4(ld00.y, ld10.y, ld01.y, ld11.y);
                float lo = min(min(limits.x, limits.y), min(limits.z, limits.w));
                float hi = max(max(limits.x, limits.y), max(limits.z, limits.w));
                // 0.17.0: this pixel's own distance, also where the four taps agree. Each low-resolution texel marched to
                // the depth at its centre only, so a thin block edge (a leaf, a fence, the rim of a log) inside sky texels
                // took their clouds: single white pixels along outlines against a cloudy sky, crawling in motion.
                float depth = texture(u_Depth, v_Uv).r;
                float dist = u_Params.x;
                if (depth < 1.0) {
                    vec4 rel = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    dist = min(dist, length(rel.xyz / rel.w));
                }
                // In front of every tap's march limit and of its low deck: no cloud between the camera and this pixel
                // (the thin decks are higher still, unless the camera is above the mid deck).
                float front = min(min(ld00.x, ld10.x), min(ld01.x, ld11.x));
                if (!debug && u_Params.z < 0.5 && dist < 0.9 * lo && dist < 0.9 * front) {
                    discard;
                }
                vec4 c;
                vec4 thin;
                if (hi <= lo * 1.02 + 0.5) {
                    // 0.2.4 fast path 2: the four taps march to the same distance, so there is no silhouette here and
                    // the plain bilinear blend is exact enough: no full-resolution depth, no weights.
                    c = bilinear;
                    bool thinEmpty = thinBilinear.a > 0.998 && max(thinBilinear.r, max(thinBilinear.g, thinBilinear.b)) < 0.002;
                    thin = thinEmpty ? thinBilinear : atmosphera_bspline(u_Thin, v_Uv);
                } else {
                    vec4 c00 = texelFetch(u_Clouds, p00, 0);
                    vec4 c10 = texelFetch(u_Clouds, p10, 0);
                    vec4 c01 = texelFetch(u_Clouds, p01, 0);
                    vec4 c11 = texelFetch(u_Clouds, p11, 0);
                    // An edge (terrain against sky, LOD tree lines): weight the taps by how well their march limit
                    // matches this pixel's own distance.
                    float ld = log(max(dist, 0.05));
                    vec4 errs = abs(log(max(limits, vec4(0.05))) - vec4(ld));
                    float nearestErr = min(min(errs.x, errs.y), min(errs.z, errs.w));
                    // 0.1.5: relative to the best-matching tap, and much sharper. exp(-6 err) alone left a far LOD tree
                    // tap (2000 blocks against the 4250 block sky limit) at about 4% weight, so sky pixels mostly over a
                    // tree texel took a quarter of their clouds from it: a thin clear rim along distant tree lines.
                    vec4 wb = vec4((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y), (1.0 - f.x) * f.y, f.x * f.y);
                    vec4 w = wb * exp(-(errs - vec4(nearestErr)) * 30.0);
                    float wsum = w.x + w.y + w.z + w.w;
                    vec4 t00 = texelFetch(u_Thin, p00, 0);
                    vec4 t10 = texelFetch(u_Thin, p10, 0);
                    vec4 t01 = texelFetch(u_Thin, p01, 0);
                    vec4 t11 = texelFetch(u_Thin, p11, 0);
                    if (wsum > 1e-4) {
                        c = (c00 * w.x + c10 * w.y + c01 * w.z + c11 * w.w) / wsum;
                        thin = (t00 * w.x + t10 * w.y + t01 * w.z + t11 * w.w) / wsum;
                    } else {
                        bool n0 = errs.x == nearestErr;
                        bool n1 = errs.y == nearestErr;
                        bool n2 = errs.z == nearestErr;
                        c = n0 ? c00 : n1 ? c10 : n2 ? c01 : c11;
                        thin = n0 ? t00 : n1 ? t10 : n2 ? t01 : t11;
                    }
                }
                // Low deck and thin decks in their order along the view.
                c = u_Params.z > 0.5 ? vec4(thin.rgb + thin.a * c.rgb, thin.a * c.a)
                        : vec4(c.rgb + c.a * thin.rgb, c.a * thin.a);
                if (debug) {
                    fragColor = vec4(c.rgb, 0.0);
                    return;
                }
                fragColor = vec4(atmosphera_shoulder(c.rgb), c.a);
            }
            """;

    /**
     * Cloud shadow map (0.2.0): each texel is a point on a horizontal reference plane inside the low deck; the clouds'
     * transmittance along the sun through the whole deck there, times the altocumulus and cirrus layers. World-locked
     * (the CPU snaps the map centre to whole texels), so shadows do not swim. Read through lib CloudShadowShader.
     */
    static final String SHADOW = COMMON + """
            uniform vec4 u_Probe0;   // xyz sun direction
            uniform vec4 u_Probe1;   // xy map centre minus camera, z map size (blocks), w reference plane height
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                vec3 sun = u_Probe0.xyz;
                if (sun.y < 0.03) {
                    fragColor = vec4(1.0);
                    return;
                }
                vec2 xz = u_Probe1.xy + (v_Uv - 0.5) * u_Probe1.z;
                vec3 p0 = vec3(xz.x, u_Probe1.w - u_Camera.x, xz.y);
                float top = u_Deck.x + u_Deck.y;
                float ta = (u_Deck.x - u_Probe1.w) / sun.y;
                float tb = (top - u_Probe1.w) / sun.y;
                int n = max(u_Info.z, 1);
                float dt = (tb - ta) / float(n);
                float t = ta + dt * 0.5;
                float od = 0.0;
                #if defined(ATMOSPHERA_FIELD) && !defined(ATMOSPHERA_FIELD_LEGACY)
                // 0.16.1: the whole sun segment through the deck in the field's core (the window is convex, so its two
                // ends are enough; no lean here, only a margin): no fade per sample.
                float sm = 512.0 + 24.0;
                atmosphera_fieldZone = atmosphera_fieldInside(p0.xz + sun.xz * ta, sm)
                        && atmosphera_fieldInside(p0.xz + sun.xz * tb, sm) ? 0 : 1;
                #endif
                for (int i = 0; i < 12; i++) {
                    if (i >= n) {
                        break;
                    }
                    od += atmosphera_density(p0 + sun * t, 1.0, 0.0) * dt;
                    t += dt;
                }
                float trans = exp(-od * u_Deck.w);
                // u_Info.w: 0 on LOW (0.2.4), where the thin decks' faint shadows are left out.
                if (u_Info.w > 0 && u_Layers.z > 0.0) {
                    vec3 pm = p0 + sun * ((u_Layers.x - u_Probe1.w) / sun.y);
                    vec2 uv;
                    vec2 region;
                    vec4 forms;
                    float albedo;
                    trans *= exp(-atmosphera_alto(pm.xz, 2.0, uv, region, forms, albedo) * 1.4);
                }
                if (u_Info.w > 0 && u_Layers.w > 0.0) {
                    vec3 ph = p0 + sun * ((u_Layers.y - u_Probe1.w) / sun.y);
                    trans *= exp(-atmosphera_cirrus(ph.xz, 2.0) * 0.45);
                }
                fragColor = vec4(trans);
            }
            """;

    /** Sun and moon cover: transmittance along the light directions from the camera, into a 2x1 target. */
    static final String PROBE = COMMON + """
            uniform vec4 u_Probe0;   // xyz sun direction
            uniform vec4 u_Probe1;   // xyz moon direction
            out vec4 fragColor;

            float atmosphera_trans(vec3 dir) {
                if (dir.y < -0.05) {
                    return 1.0;
                }
                float trans = 1.0;
                vec2 seg = atmosphera_slab(u_Deck.x, u_Deck.x + u_Deck.y, dir, u_Camera.y);
                if (seg.x < seg.y) {
                    float dt = (seg.y - seg.x) / 24.0;
                    float t = seg.x + dt * 0.5;
                    float od = 0.0;
                    for (int i = 0; i < 24; i++) {
                        od += atmosphera_density(dir * t, 1.0, 0.0) * dt;
                        t += dt;
                    }
                    trans = exp(-od * u_Deck.w);
                }
                float tm = atmosphera_plane(u_Layers.x, dir);
                if (tm > 0.0 && u_Layers.z > 0.0) {
                    vec2 uv;
                    vec2 region;
                    vec4 forms;
                    float albedo;
                    trans *= exp(-atmosphera_alto((dir * tm).xz, 2.0, uv, region, forms, albedo) * 1.4 / max(dir.y, 0.06));
                }
                float th = atmosphera_plane(u_Layers.y, dir);
                if (th > 0.0 && u_Layers.w > 0.0) {
                    trans *= exp(-atmosphera_cirrus((dir * th).xz, 2.0) * 0.45 / max(dir.y, 0.06));
                }
                return trans;
            }

            void main() {
                fragColor = vec4(atmosphera_trans(gl_FragCoord.x < 1.0 ? u_Probe0.xyz : u_Probe1.xyz));
            }
            """;
}
