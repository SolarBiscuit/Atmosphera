package com.solarbiscuit.atmosphera.atmosphera.cloud;

/** The clouds' GLSL (0.23.0): the one way to read the cloud map, and the flat view of it for tests. */
public final class CloudGlsl {
    private CloudGlsl() {
    }

    /**
     * {@code cloud_map(rel)}: cover, type, top height (0..1 of the deck) and rain over a place, given in blocks from the
     * camera. Every pass reads the sky through this, so they agree. Outside the reach there is no cloud.
     */
    public static final String MAP = """
            uniform sampler2D u_CloudFrom;
            uniform sampler2D u_CloudTo;
            uniform vec4 u_CloudMap;   // xy the camera's place in the map (0..1), z mix, w 1 / map size in blocks
            uniform vec4 u_CloudDeck;  // x the clouds' base over the camera, y the deck's thickness, z reach, w 1 / fade width

            vec4 cloud_map(vec2 rel) {
                vec2 uv = u_CloudMap.xy + rel * u_CloudMap.w;
                vec4 m = mix(textureLod(u_CloudFrom, uv, 0.0), textureLod(u_CloudTo, uv, 0.0), u_CloudMap.z);
                m.r *= clamp((u_CloudDeck.z - length(rel)) * u_CloudDeck.w, 0.0, 1.0);
                return m;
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
