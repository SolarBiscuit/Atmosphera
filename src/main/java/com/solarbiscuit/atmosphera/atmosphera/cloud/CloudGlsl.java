package com.solarbiscuit.atmosphera.atmosphera.cloud;

/**
 * The clouds' GLSL. {@link #MAP} is the one way to read the cloud map and {@link #DENSITY} the one place that says where
 * there is cloud: the sun map, the dome and the near march all call them, so shadows, light and shapes agree.
 * Quality changes the number of steps and cells, never these functions.
 * <p>
 * Places are in blocks from the pass's own <em>middle</em>: the camera, or the point a dome is drawn from. Heights
 * {@code y} are 0..1 of the deck.
 */
public final class CloudGlsl {
    private CloudGlsl() {
    }

    /**
     * {@code cloud_map(rel)}: cover, type, top height (0..1 of the deck) and rain over a place. Outside the reach there is
     * no cloud.
     */
    public static final String MAP = """
            uniform sampler2D u_CloudFrom;
            uniform sampler2D u_CloudTo;
            uniform vec4 u_CloudMap;   // xy the middle's place in the map (0..1), z mix, w 1 / map size in blocks
            uniform vec4 u_CloudDeck;  // x the clouds' base over the middle, y the deck's thickness, z reach, w the highest cloud's top (0..1)

            vec4 cloud_map(vec2 rel) {
                vec2 uv = u_CloudMap.xy + rel * u_CloudMap.w;
                vec4 m = mix(textureLod(u_CloudFrom, uv, 0.0), textureLod(u_CloudTo, uv, 0.0), u_CloudMap.z);
                m.r *= clamp((u_CloudDeck.z - length(rel)) / 900.0, 0.0, 1.0);
                return m;
            }
            """;

    /**
     * {@code cloud_density(rel, y, m, fine)}: how much of the light one block of cloud takes, over a place whose map reading
     * is {@code m}. {@code fine}: the width in blocks the caller can show; finer billows are left out.
     */
    public static final String DENSITY = """
            uniform sampler3D u_CloudShape;
            uniform sampler3D u_CloudDetail;
            uniform vec4 u_CloudAir;   // xyz the middle's place in the noise (repeats), w the thickest cloud's density a block

            const float CLOUD_SHAPE = 1.0 / 640.0;  // blocks after which the billows repeat; the detail eight times as often

            // The share of a column's cloud there can be at this height: a flat base, a body and a rounded top.
            float cloud_body(float y, vec4 m) {
                float q = y / max(m.b, 0.03);
                if (q >= 1.0 || y <= 0.0) {
                    return 0.0;
                }
                float heap = clamp(m.g * 2.0, 0.0, 1.0);  // 0 a sheet, 1 a heap
                float base = smoothstep(0.0, mix(0.2, 0.08, heap), q);
                return m.r * base * (1.0 - pow(q, mix(2.0, 3.0, heap)));
            }

            // After cloud_density has found nothing: how close it came to a cloud there, below 0 and larger for closer.
            float cloud_miss;

            float cloud_density(vec3 rel, float y, vec4 m, float fine) {
                float body = cloud_body(y, m);
                if (body <= 0.004) {
                    float q = y / max(m.b, 0.03);
                    cloud_miss = 0.2 * m.r - 1.0 - max(0.0, max(q - 1.0, -q));
                    return 0.0;
                }
                vec3 at = rel * CLOUD_SHAPE + u_CloudAir.xyz;
                float n = textureLod(u_CloudShape, at, log2(max(fine * CLOUD_SHAPE * 128.0, 1.0))).r;
                float d = body + (n - 1.0) * 0.8;
                if (d <= 0.0) {
                    cloud_miss = d;
                    return 0.0;
                }
                cloud_miss = 0.0;
                if (fine < 16.0) {
                    // heads on the crown, wisps at the base, and only where the cloud is thin
                    float w = textureLod(u_CloudDetail, at * 8.0, log2(max(fine * CLOUD_SHAPE * 256.0, 1.0))).r;
                    w = mix(w, 1.0 - w, clamp(y / max(m.b, 0.03) * 4.0, 0.0, 1.0));
                    d -= w * 0.3 * (1.0 - smoothstep(0.0, 0.5, d)) * (1.0 - smoothstep(8.0, 16.0, fine));
                }
                return clamp(d * 3.5, 0.0, 1.0) * u_CloudAir.w * (1.0 + m.a);
            }
            """;

    /**
     * The sun map: over each place on the deck's base, how much light is left at four heights of the ray that ends there.
     * {@code cloud_sun(rel, y)}: the optical depth between a point and the sun (or moon).
     */
    public static final String SUN = """
            uniform sampler2D u_CloudSun;
            uniform vec4 u_CloudRay;   // xy blocks a ray of the light moves sideways from the deck's top to its base, z its length

            float cloud_sun(vec2 rel, float y) {
                vec4 s = textureLod(u_CloudSun, u_CloudMap.xy + (rel + u_CloudRay.xy * y) * u_CloudMap.w, 0.0);
                float h = clamp(y, 0.0, 1.0) * 4.0;
                float left = h < 1.0 ? mix(s.r, s.g, h) : h < 2.0 ? mix(s.g, s.b, h - 1.0) : h < 3.0 ? mix(s.b, s.a, h - 2.0)
                        : mix(s.a, 1.0, h - 3.0);
                return -4.0 * log(max(left, 0.004));
            }
            """;

    /** Draws the sun map: down every ray of the light in sixteen steps. */
    public static final String SUN_DRAW = """
            uniform vec4 u_CloudRay;
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                // the place on the base this cell stands for, in the copy of the map nearest to the middle
                vec2 foot = (fract(v_Uv - u_CloudMap.xy + 0.5) - 0.5) / u_CloudMap.w;
                float stride = u_CloudRay.z / 16.0;
                float depth = 0.0;
                vec4 left = vec4(1.0);
                for (int i = 15; i >= 0; i--) {
                    float y = (float(i) + 0.5) / 16.0;
                    vec3 at = vec3(foot - u_CloudRay.xy * y, 0.0).xzy;
                    vec4 m = cloud_map(at.xz);
                    at.y = u_CloudDeck.x + y * u_CloudDeck.y;
                    depth += cloud_density(at, y, m, 24.0) * stride;
                    if (i % 4 == 0) {
                        left = vec4(exp(-0.25 * depth), left.xyz);  // the lowest comes last and ends in x
                    }
                }
                fragColor = left;
            }
            """;

    /**
     * The shadows on the ground, from a finished sun map: the light left under the clouds at twice its detail, along smooth curves between its
     * cells (Mitchell's filter, which neither blurs small clouds away nor rings). Read straight from the sun map shadows were square.
     */
    public static final String SHADE_DRAW = """
            uniform sampler2D u_CloudSun;
            out vec4 fragColor;

            vec4 weights(float t) {
                vec2 a = vec2(t, 1.0 - t);
                vec2 b = a + 1.0;
                vec2 inner = ((7.0 * a - 12.0) * a * a + 16.0 / 3.0) / 6.0;
                vec2 outer = (((-7.0 / 3.0 * b + 12.0) * b - 20.0) * b + 32.0 / 3.0) / 6.0;
                return vec4(outer.x, inner.x, inner.y, outer.y);
            }

            float light(ivec2 cell, ivec2 size) {
                return texelFetch(u_CloudSun, cell % size, 0).r;
            }

            void main() {
                ivec2 size = textureSize(u_CloudSun, 0);
                vec2 at = gl_FragCoord.xy * 0.5 - 0.5;
                ivec2 cell = ivec2(floor(at)) + size - 1;
                vec4 across = weights(fract(at.x));
                vec4 down = weights(fract(at.y));
                float sum = 0.0;
                for (int i = 0; i < 4; i++) {
                    vec4 left = vec4(light(cell + ivec2(0, i), size), light(cell + ivec2(1, i), size), light(cell + ivec2(2, i), size),
                            light(cell + ivec2(3, i), size));
                    left *= left;
                    sum += dot(left * left, across) * down.x;
                    down = down.yzwx;
                }
                fragColor = vec4(clamp(sum, 0.0, 1.0), 0.0, 0.0, 1.0);
            }
            """;

    /**
     * Directions on the dome: half a sphere (up or down) or all of it on a square, about the same size of cell everywhere.
     * Distances are kept in a byte as steps of 2%.
     */
    public static final String DOME = """
            vec3 dome_dir(vec2 uv, float side) {
                vec2 q = uv * 2.0 - 1.0;
                if (side > 1.5) {
                    float y = 1.0 - abs(q.x) - abs(q.y);
                    if (y < 0.0) {
                        q = (1.0 - abs(q.yx)) * vec2(q.x < 0.0 ? -1.0 : 1.0, q.y < 0.0 ? -1.0 : 1.0);
                    }
                    return normalize(vec3(q.x, y, q.y));
                }
                vec2 p = vec2(q.x + q.y, q.x - q.y) * 0.5;
                return normalize(vec3(p.x, (1.0 - abs(p.x) - abs(p.y)) * (side > 0.5 ? -1.0 : 1.0), p.y));
            }

            vec2 dome_uv(vec3 dir, float side) {
                vec2 p = dir.xz / (abs(dir.x) + abs(dir.y) + abs(dir.z));
                if (side > 1.5) {
                    if (dir.y < 0.0) {
                        p = (1.0 - abs(p.yx)) * vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
                    }
                    return p * 0.5 + 0.5;
                }
                return vec2(p.x + p.y, p.x - p.y) * 0.5 + 0.5;
            }

            // Half of a picture lies under the deck. Over the curved deck a ray is highest at one of its ends, so when it is under the deck
            // at the end of its reach, it meets no cloud before. From above the deck nothing is met upward. base: see u_DomeMix.z.
            bool cloud_none(float up, float reach, float base, float curve) {
                return base > 0.0 ? reach * up + reach * reach * 0.5 * curve + 8.0 + 0.004 * reach < base : base < 0.0 && up > 0.02;
            }

            float dome_pack(float dist) {
                return clamp(log2(max(dist, 48.0) / 48.0) / 7.5, 0.0, 1.0);
            }

            float dome_dist(float kept) { // 0.25.10: not "packed", a reserved word that NVIDIA refuses
                return 48.0 * exp2(kept * 7.5);
            }
            """;

    /**
     * {@code cloud_march(dir, start, end, steps, cell)}: the light a ray collects between two distances. Returns light
     * from the sun, light from the sky, what is still seen through, and the distance of what is seen.
     */
    public static final String MARCH = """
            uniform vec4 u_CloudLight;  // xyz towards the sun or moon, w 1 / the curve's radius: far clouds sink to the horizon

            // Height over the middle that a point on the ray has for the deck.
            float cloud_rise(float t, float up) {
                return t * up + t * t * 0.5 * u_CloudLight.w;
            }

            // Where the ray is between the deck's base and its highest cloud: near and far distance, far < near when nowhere.
            vec2 cloud_span(float up) {
                float k = 0.5 * u_CloudLight.w;
                float low = u_CloudDeck.x;
                float high = low + u_CloudDeck.y * u_CloudDeck.w;
                float a = up * up + 4.0 * k * low;
                float b = up * up + 4.0 * k * high;
                if (b < 0.0) {
                    return vec2(1.0, 0.0);
                }
                float highNear = (-up - sqrt(b)) / (2.0 * k);
                float highFar = (-up + sqrt(b)) / (2.0 * k);
                float lowNear = a < 0.0 ? 1e9 : (-up - sqrt(a)) / (2.0 * k);
                float lowFar = a < 0.0 ? 1e9 : (-up + sqrt(a)) / (2.0 * k);
                if (low > 0.0) {
                    return vec2(lowFar, highFar);                               // from below
                }
                if (high < 0.0) {
                    return up < 0.0 ? vec2(highNear, min(lowNear, highFar)) : vec2(1.0, 0.0);  // from above
                }
                return vec2(0.0, lowNear > 0.0 ? min(lowNear, highFar) : highFar);  // from inside
            }

            // Sunlight, skylight, what is still seen of the sky behind, and the distance: the cloud's, or of the place where a ray that
            // meets none comes closest to one, so that the distance does not jump at a cloud's edge (the composite moves clouds by it).
            vec4 cloud_march(vec3 dir, float start, float end, int steps, float cell) {
                float seen = 1.0;
                float sun = 0.0;
                float sky = 0.0;
                float far = 0.0;
                float weight = 0.0;
                float t = start;
                float miss = -1e9;
                float missed = end;
                float jump = 0.0;
                int finer = 0;
                bool inside = false;
                for (int i = 0; i < steps && t < end && seen > 0.02; i++) {
                    vec3 at = dir * t;
                    at.y = cloud_rise(t, dir.y);
                    float y = (at.y - u_CloudDeck.x) / u_CloudDeck.y;
                    vec4 m = cloud_map(at.xz);
                    float fine = max(t * cell, 2.0);
                    float stride = clamp(t * 0.014, 5.0, 32.0);
                    float d = cloud_density(at, y, m, fine);
                    if (d <= 0.0) {
                        if (m.r > 0.004 && cloud_miss > miss) {
                            miss = cloud_miss;
                            missed = t;
                        }
                        if (finer > 0) {
                            finer--;
                        } else {
                            inside = false;
                            // longer where no cloud can be: under a cover of 0.05 the noise makes none
                            jump = m.r <= 0.05 ? max(stride * 2.5, 24.0) : stride * 1.25;
                        }
                        t += jump;
                        continue;
                    }
                    if (!inside && jump > 0.0) {
                        // the edge lies behind: three finer steps look for it, and end where this one is
                        inside = true;
                        t -= jump * 0.75;
                        jump *= 0.25;
                        finer = 3;
                        continue;
                    }
                    inside = true;
                    finer = 0;
                    float run = min(clamp(0.45 / d, 5.0, stride), end - t);
                    // the billow between this point and the light, then what the sun map knows of the rest of the way
                    vec3 toward = u_CloudLight.xyz * 14.0;
                    float beside = cloud_density(at + toward, y + toward.y / u_CloudDeck.y, m, fine * 1.5);
                    float depth = (d * 0.35 + beside * 0.65) * 22.0
                            + cloud_sun(at.xz + toward.xz * 2.0, y + 2.0 * toward.y / u_CloudDeck.y);
                    float lit = 0.62 * exp(-depth) + 0.27 * exp(-0.3 * depth) + 0.11 * exp(-0.07 * depth);
                    float open = mix(0.42, 1.0, smoothstep(0.0, 1.0, y / max(m.b, 0.05))) * (1.0 - 0.45 * m.a);
                    open *= 1.0 - 0.35 * clamp(beside / u_CloudAir.w, 0.0, 1.0);
                    float passed = exp(-d * run);
                    float part = seen * (1.0 - passed);
                    sun += part * lit;
                    sky += part * open;
                    far += part * t;
                    weight += part;
                    seen *= passed;
                    t += run;
                    jump = 0.0;
                }
                return vec4(sun, sky, seen <= 0.02 ? 0.0 : seen, weight > 0.0 ? far / weight : missed);
            }
            """;

    /** Draws a part of a dome: every cell a direction from its middle, everything farther than the near march. */
    public static final String DOME_DRAW = """
            uniform vec4 u_Dome;   // x side, y steps, z where it begins (blocks), w a cell's width at distance 1
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                vec3 dir = dome_dir(v_Uv, u_Dome.x);
                vec2 span = cloud_span(dir.y);
                float start = max(span.x, u_Dome.z);
                float end = min(span.y, u_CloudDeck.z);
                if (end <= start) {
                    fragColor = vec4(0.0, 0.0, 0.0, dome_pack(span.y > span.x ? min(span.x, 8000.0) : 8000.0));
                    return;
                }
                vec4 c = cloud_march(dir, start, end, int(u_Dome.y), u_Dome.w);
                // square roots: thin clouds get most of the byte's steps
                fragColor = vec4(sqrt(clamp(c.xy, 0.0, 1.0)), sqrt(1.0 - c.z), dome_pack(c.w));
            }
            """;

    /**
     * The clouds round the camera, at a quarter or half of the picture's size: every ray from the camera to the edge of the ball that the
     * dome leaves out, or to the land in front of it. Finished color times cover, and the cover.
     */
    public static final String NEAR_DRAW = """
            uniform sampler2D u_Depth;
            uniform mat4 u_InvViewProj;
            uniform vec4 u_Near;   // xyz camera minus the dome's middle, w the ball's radius
            uniform vec4 u_Glow;   // xyz towards the sun or moon itself
            uniform vec2 u_NearCell;  // x steps, y a cell's width at distance 1
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                vec2 span = cloud_span(dir.y);
                float b = dot(u_Near.xyz, dir);
                float end = min(span.y, sqrt(max(b * b - dot(u_Near.xyz, u_Near.xyz) + u_Near.w * u_Near.w, 0.0)) - b);
                float depth = textureLod(u_Depth, v_Uv, 0.0).r;
                if (depth < 1.0) {
                    vec4 rel = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    end = min(end, length(rel.xyz / rel.w));
                }
                float start = max(span.x, 0.5);
                if (end <= start) {
                    fragColor = vec4(0.0);
                    return;
                }
                vec4 c = cloud_march(dir, start, end, int(u_NearCell.x), u_NearCell.y);
                vec3 light = cloud_flash(cloud_light(c.xyz, dir, u_Glow.xyz), dir * c.w, c.y / max(1.0 - c.z, 1e-4));
                fragColor = vec4(light * (1.0 - c.z), 1.0 - c.z);
            }
            """;

    /**
     * {@code cloud_light(c, dir, light)}: the display color of collected light {@code c} (sun, sky, seen through), with
     * the glow round the sun. {@code cloud_air(dist)}: what the air in front leaves of a cloud. A far cloud fades into the
     * sky already drawn behind it, so its haze has the sky's color, whoever drew the sky.
     */
    public static final String LOOK = """
            uniform vec4 u_CloudSunColor;  // rgb light of the sun or moon on the clouds, w exposure
            uniform vec4 u_CloudSkyColor;  // rgb light of the sky on them, w strength of the bright rim
            uniform float u_CloudHaze;     // 1 / the distance at which the air hides 63%

            uniform vec4 u_Bolt[2];        // lightning: xyz from the camera, w its strength now
            uniform float u_BoltReach;     // 1 / the blocks its light goes

            // Lightning inside the clouds: white-blue round its place, and less where little of the sky's light gets to.
            vec3 cloud_flash(vec3 color, vec3 at, float open) {
                float glow = 0.0;
                for (int i = 0; i < 2; i++) {
                    if (u_Bolt[i].w > 0.0) {
                        float d = length(at - u_Bolt[i].xyz) * u_BoltReach;
                        float near = max(1.0 - d, 0.0);
                        glow += 2.0 * u_Bolt[i].w * near * near / (1.0 + 6.0 * d * d);
                    }
                }
                return color + (1.0 - color) * min(glow, 1.0) * (0.55 + 0.45 * clamp(open, 0.0, 1.0)) * vec3(0.82, 0.88, 1.0);
            }

            float cloud_air(float dist) {
                return exp(-dist * u_CloudHaze);
            }

            vec3 cloud_light(vec3 c, vec3 dir, vec3 light) {
                float to = dot(dir, light);
                float thin = c.z;
                // thin cloud passes the light on forwards, thick cloud spreads it evenly
                float rim = 0.9 * pow(max(to, 0.0), 6.0) + 2.6 * pow(max(to, 0.0), 48.0) + 6.0 * pow(max(to, 0.0), 500.0);
                float phase = 0.82 + 0.18 * to * to + rim * u_CloudSkyColor.w * (0.22 + 0.78 * thin);
                float share = max(1.0 - thin, 1e-4);
                vec3 lum = (c.x * phase * u_CloudSunColor.rgb + c.y * u_CloudSkyColor.rgb) / share;
                return pow(max(vec3(1.0) - exp(-lum * u_CloudSunColor.w), 0.0), vec3(1.0 / 2.2));
            }
            """;

    /** {@code dome_read(map, at, dir)}: a dome seen from beside its middle: light and cover, and the distance. */
    public static final String READ = """
            float dome_at(sampler2D map, vec2 uv) {
                return dome_dist(textureLod(map, uv, 0.0).a);
            }

            // How far what a cell holds is from where the ray expects it: 0 = it is the cloud looked for.
            float dome_off(vec4 at, float dist, float found) {
                return smoothstep(0.3, 0.6, abs(dist / found - 1.0)) * smoothstep(0.002, 0.004, length(at.xyz) * abs(1.0 / dist - 1.0 / found));
            }

            // Light and cover squared again, and the distance; the direction is moved by what the stored distance says.
            vec4 dome_read(sampler2D map, vec4 at, vec3 dir) {
                float first = dome_at(map, dome_uv(dir, at.w));
                float dist = dome_at(map, dome_uv(normalize(at.xyz + dir * first), at.w));
                vec3 from = normalize(at.xyz + dir * dist);
                float found = dome_at(map, dome_uv(from, at.w));
                if (dome_off(at, dist, found) > 0.0) {
                    // at an outline: the cloud behind it, then the one in front, and if neither is there, what covers the one behind
                    float low = min(first, min(dist, found));
                    dist = max(first, max(dist, found));
                    from = normalize(at.xyz + dir * dist);
                    found = dome_at(map, dome_uv(from, at.w));
                    if (dome_off(at, dist, found) > 0.0) {
                        vec3 other = normalize(at.xyz + dir * low);
                        float there = dome_at(map, dome_uv(other, at.w));
                        if (dome_off(at, low, there) <= 0.0) {
                            from = other;
                        }
                    }
                }
                vec4 s = textureLod(map, dome_uv(from, at.w), 0.0);
                if (at.w < 1.5 && (at.w > 0.5 ? from.y > 0.0 : from.y < 0.0)) {
                    s.rgb = vec3(0.0);
                }
                return vec4(s.rgb * s.rgb, dome_dist(s.a));
            }
            """;

    /** The sky as the library's SkyView lays it out, with the clouds over it, for the water (0.25.11). */
    public static final String MIRROR = """
            uniform sampler2D u_DomeTo;
            uniform sampler2D u_Sky;
            uniform vec4 u_DomeAtTo;
            uniform vec4 u_DomeMix;     // x 1 = u_Sky holds the sky, else it is another mod's; z and w as in the far pass
            uniform vec4 u_CloudLight;
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                float azimuth = (v_Uv.x - 0.5) * 6.2831853;
                float up = v_Uv.y * v_Uv.y * 1.5707963;
                vec3 dir = vec3(cos(up) * cos(azimuth), sin(up), cos(up) * sin(azimuth));
                vec3 sky = u_DomeMix.x > 0.5 ? textureLod(u_Sky, v_Uv, 0.0).rgb
                        : mix(atmos_FogColor.rgb, atmos_SkyColor.rgb, smoothstep(0.0, 0.35, dir.y));
                fragColor = vec4(sky, 1.0);
                if (cloud_none(dir.y, u_DomeMix.w, u_DomeMix.z, u_CloudLight.w)) {
                    return;
                }
                vec4 c = dome_read(u_DomeTo, u_DomeAtTo, dir);
                if (c.b > 0.002) {
                    float cover = c.b * cloud_air(c.a);
                    vec3 light = cloud_flash(cloud_light(vec3(c.rg, 1.0 - c.b), dir, u_CloudLight.xyz), dir * c.a, c.g / c.b);
                    fragColor.rgb = mix(sky, light, cover);
                }
            }
            """;

    /**
     * The far clouds as finished color times cover, and the cover, at a part of the picture's size (0.25.2): the two domes, moved to where the
     * camera is now, and their light. It knows nothing of the land, so nothing of it is smeared over an edge; {@link #JOIN} does.
     */
    public static final String FAR_DRAW = """
            uniform sampler2D u_DomeFrom;
            uniform sampler2D u_DomeTo;
            uniform sampler2D u_NearMap;
            uniform vec4 u_DomeAtFrom;  // xyz camera minus the dome's middle (blocks, in the air's own coordinates), w side
            uniform vec4 u_DomeAtTo;
            // x crossfade, y 1 = the clouds round the camera are in u_NearMap, z the deck's base over the camera (-1 above the deck, 0 inside), w the map's reach
            uniform vec4 u_DomeMix;
            uniform vec4 u_CloudLight;  // xyz towards the sun or moon, w 1 / the curve's radius
            uniform mat4 u_InvViewProj;
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                fragColor = vec4(0.0);
                if (u_DomeMix.y > 0.5 && textureLod(u_NearMap, v_Uv, 0.0).a >= 0.9999) {
                    return;  // behind a cloud that is close and hides it
                }
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                if (cloud_none(dir.y, u_DomeMix.w, u_DomeMix.z, u_CloudLight.w)) {
                    return;
                }
                vec4 c = mix(dome_read(u_DomeFrom, u_DomeAtFrom, dir), dome_read(u_DomeTo, u_DomeAtTo, dir), u_DomeMix.x);
                if (c.b > 0.002) {
                    float cover = c.b * cloud_air(c.a);
                    vec3 light = cloud_light(vec3(c.rg, 1.0 - c.b), dir, u_CloudLight.xyz);
                    fragColor = vec4(cloud_flash(light, dir * c.a, c.g / c.b) * cover, cover);
                }
            }
            """;

    /** One pixel for {@link CloudShade}: how much of the sun the clouds hide from the camera, and how much of its light reaches it. */
    public static final String PROBE = """
            uniform sampler2D u_DomeTo;
            uniform sampler2D u_CloudShade;
            uniform vec4 u_DomeAtTo;
            uniform vec4 u_CloudLight;  // xyz towards the sun or moon, w 1 = the dome lacks the clouds close by
            uniform vec4 u_Place;       // both as the frame slots atmos_CloudShadow and atmos_CloudShadow2 have them, at full strength
            uniform vec4 u_Ray;
            out vec4 fragColor;

            float hidden(vec3 dir) {
                float dist = dome_dist(textureLod(u_DomeTo, dome_uv(dir, u_DomeAtTo.w), 0.0).a);
                vec3 from = normalize(u_DomeAtTo.xyz + dir * dist);
                if (u_DomeAtTo.w < 1.5 && (u_DomeAtTo.w > 0.5 ? from.y > 0.0 : from.y < 0.0)) {
                    return 0.0;
                }
                float c = textureLod(u_DomeTo, dome_uv(from, u_DomeAtTo.w), 0.0).b;
                return c * c;
            }

            void main() {
                // the middle and four places on the edge of the disc
                vec3 side = normalize(cross(u_CloudLight.xyz, vec3(0.0, 0.0, 1.0))) * 0.012;
                vec3 up = cross(u_CloudLight.xyz, side);
                float c = 0.2 * (hidden(u_CloudLight.xyz) + hidden(normalize(u_CloudLight.xyz + side)) + hidden(normalize(u_CloudLight.xyz - side))
                        + hidden(normalize(u_CloudLight.xyz + up)) + hidden(normalize(u_CloudLight.xyz - up)));
                float left = textureLod(u_CloudShade, u_Place.xy + u_Ray.yz * u_Ray.x * u_Place.z, 0.0).r;
                float light = 1.0 - clamp(1.0 + u_Ray.x * u_Ray.w, 0.0, 1.0) * (1.0 - left);
                fragColor = vec4(u_CloudLight.w > 0.5 ? max(c, 1.0 - light) : c, light, 0.0, 1.0);
            }
            """;

    /** Lays the far and then the close clouds over the scene, behind the land that stands before them: two reads for a pixel of sky. */
    public static final String JOIN = """
            uniform sampler2D u_Depth;
            uniform sampler2D u_DomeTo;
            uniform sampler2D u_NearMap;
            uniform sampler2D u_FarMap;
            uniform vec4 u_DomeAtTo;
            uniform vec4 u_DomeMix;
            uniform vec4 u_CloudLight;
            uniform vec4 u_Forward;     // xyz where the camera looks, w 1 = Distant Horizons' depth is bound
            uniform mat4 u_InvViewProj;
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                float depth = textureLod(u_Depth, v_Uv, 0.0).r;
                float stands = 1.0;
                bool lods = u_Forward.w > 0.5;
                if (depth < 1.0 || lods) {
                    vec4 rel = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    vec3 to = rel.xyz / rel.w;
                    float land = length(to);
                    vec3 dir = to / land;
                    land = depth < 1.0 ? land : 1e9;
                    if (lods) {
                        float lod = atmos_lodDistance(v_Uv);
                        land = lod < 1e8 ? min(land, lod / max(dot(dir, u_Forward.xyz), 1e-3)) : land;
                    }
                    if (land < 1e8) {
                        // the reach is 1.12 of the way to the land: as far as the soft edge below looks, and a cell more
                        if (cloud_none(dir.y, min(land * 1.12, u_DomeMix.w), u_DomeMix.z, u_CloudLight.w)) {
                            discard;
                        }
                        // softly into a mountain that stands in the cloud
                        float dist = dome_dist(textureLod(u_DomeTo, dome_uv(dir, u_DomeAtTo.w), 0.0).a);
                        dist = dome_dist(textureLod(u_DomeTo, dome_uv(normalize(u_DomeAtTo.xyz + dir * dist), u_DomeAtTo.w), 0.0).a);
                        stands = smoothstep(0.9, 1.05, land / dist);
                    }
                }
                vec4 near = u_DomeMix.y > 0.5 ? textureLod(u_NearMap, v_Uv, 0.0) : vec4(0.0);
                vec4 c = near.a < 0.9999 && stands > 0.0 ? textureLod(u_FarMap, v_Uv, 0.0) * stands : vec4(0.0);
                if (max(c.a, near.a) <= 0.002) {
                    discard;
                }
                fragColor = vec4(c.rgb * (1.0 - near.a) + near.rgb, (1.0 - c.a) * (1.0 - near.a));
            }
            """;

    /**
     * The map as a flat sheet at the clouds' height: white by cover, tinted by type (blue sheets, white heaps, red
     * storms), darker with rain, with a grid line every 1,536 blocks.
     */
    public static final String FLAT = """
            uniform sampler2D u_Depth;
            uniform mat4 u_InvViewProj;
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                float depth = texture(u_Depth, v_Uv).r;
                vec4 far = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, 1.0, 1.0);
                vec3 dir = normalize(far.xyz / far.w);
                float dist = u_CloudDeck.x / dir.y;
                if (dist <= 0.0 || dist > 60000.0) {
                    discard;
                }
                if (depth < 1.0) {
                    vec4 rel = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    if (length(rel.xyz / rel.w) < dist) {
                        discard;
                    }
                }
                vec2 at = dir.xz * dist;
                vec4 m = cloud_map(at);
                vec3 kind = m.g < 0.5 ? mix(vec3(0.45, 0.65, 1.0), vec3(1.0), m.g * 2.0) : mix(vec3(1.0), vec3(1.0, 0.45, 0.35), m.g * 2.0 - 1.0);
                vec3 color = kind * (0.45 + 0.55 * m.b) * (1.0 - 0.5 * m.a);
                vec2 cell = abs(fract((u_CloudMap.xy + at * u_CloudMap.w) * 8.0) - 0.5);
                float line = length(at) < u_CloudDeck.z ? step(0.495, max(cell.x, cell.y)) : 0.0;
                float alpha = max(m.r, line * 0.35);
                fragColor = vec4(mix(color, vec3(1.0, 0.9, 0.2), line * 0.5) * alpha, 1.0 - alpha);
            }
            """;
}
