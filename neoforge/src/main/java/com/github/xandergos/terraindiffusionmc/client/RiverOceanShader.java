package com.github.xandergos.terraindiffusionmc.client;

import java.util.Optional;

/** Adapt the assembled pair in memory. Nothing is stored on the pack or retained across a reload. */
public final class RiverOceanShader {
    private static final String VERTEX = "vec3 physics_oceanVertex(const in vec3 position) {";
    private static final String FRAGMENT = "PhysicsOceanData physics_oceanFragment() {";
    private static final String FLOW = "tdRiverCurrent";

    private RiverOceanShader() { }

    // The original mesh has -1, 0, or positive multiples of 1/RANGE (RANGE is a signed byte).
    // Decode the two signed components *before* rasterization. Only velocity and coverage interpolate.
    private static final String DECODE = """
            out vec3 tdRiverCurrent;
            """ + VERTEX + """

                float tdCode = physics_waviness * 134217728.0 - 65536.0;
                tdRiverCurrent = vec3(0.0);
                if (tdCode >= 0.0 && tdCode < 65536.0 && tdCode == floor(tdCode)) {
                    vec2 tdBytes = vec2(floor(tdCode / 256.0), mod(tdCode, 256.0));
                    tdRiverCurrent = vec3((tdBytes - 128.0) / 127.0, 1.0);
                }
            """;

    // Keep the original response to splashes. Remove only the ocean component of the slope.
    // The reference frame is the same continuous mesh-independent origin as the ocean simulation.
    private static final String SHADE = """
            in vec3 tdRiverCurrent;
            // Differentiate a smooth, signed height field. Adjacent cells share both value and slope.
            vec2 tdRiverGradient(vec2 p) {
                uvec2 cell = uvec2(ivec2(floor(p)));
                uvec4 h = (cell.x + uvec4(0, 1, 0, 1)) * 0x9e3779b9u
                        + (cell.y + uvec4(0, 0, 1, 1)) * 0x85ebca77u;
                h = (h ^ (h >> 16u)) * 0x7feb352du;
                vec4 heights = vec4(h >> 8u) * (1.0 / 8388608.0) - 1.0;
                vec2 f = fract(p);
                vec2 w = f * f * (3.0 - 2.0 * f);
                vec2 delta = mix(heights.yz - heights.xx, heights.ww - heights.zy, w.yx);
                return 6.0 * f * (1.0 - f) * delta;
            }
            vec2 tdRiverSlope(vec2 p, float detail) {
                vec2 q = p + 0.16 * sin(p.yx * vec2(1.61, 2.13) + 0.65 * sin(p));
                const mat2 turn = mat2(0.8, 0.6, -0.6, 0.8);
                vec2 wide = tdRiverGradient(q * 1.65);
                vec2 fine = tdRiverGradient(turn * q * 3.85) * turn;
                return wide + detail * fine;
            }
            PhysicsOceanData tdBaseOceanFragment();
            PhysicsOceanData physics_oceanFragment() {
                PhysicsOceanData surface = tdBaseOceanFragment();
                float pixel = length(fwidth(physics_fftPosition));
                float coverage = smoothstep(0.0, 1.0, tdRiverCurrent.z);
                if (coverage > 0.0) {
                    vec2 flow = tdRiverCurrent.xy / max(tdRiverCurrent.z, 0.001);
                    float speed = length(flow);
                    vec2 velocity = flow * (3.8 / sqrt(max(speed, 0.001)));
                    vec2 p = physics_fftPosition - physics_waveOffset;
                    // Crossfade two bounded advections so bends cannot stretch with elapsed time.
                    vec2 clock = physics_globalTime * 0.5 + vec2(0.0, 0.5);
                    vec2 phase = fract(clock);
                    // Change each sample origin only while its contribution is zero.
                    vec2 offset = 64.0 * fract(floor(clock) * vec2(0.618034, 0.414214));
                    float detail = mix(0.49, 1.25, smoothstep(0.22, 0.53, speed))
                                 * (1.0 - smoothstep(0.08, 0.20, pixel));
                    vec2 a = tdRiverSlope(p - velocity * (2.0 * phase.x - 1.0) + offset.x, detail);
                    vec2 b = tdRiverSlope(p - velocity * (2.0 * phase.y - 1.0) + vec2(5.1, 1.3) - offset.y, detail);
                    float fade = smoothstep(0.0, 1.0, abs(2.0 * phase.x - 1.0));
                    // Keep the variance steady even when both layers contribute equally.
                    vec2 slope = mix(a, b, fade) * (0.007 + 0.014 * speed)
                               * inversesqrt(1.0 - 2.0 * fade * (1.0 - fade))
                               * (1.0 - smoothstep(0.07, 0.26, pixel));
                    vec2 base = surface.oceanNormal.xz / max(surface.oceanNormal.y, 0.001);
                    vec2 combined = surface.normal.xz / max(surface.normal.y, 0.001);
                    vec2 result = combined + coverage * (slope - base);
                    surface.normal = normalize(vec3(result.x, 1.0, result.y));
                    surface.foam *= 1.0 - coverage;
                }
                return surface;
            }
            PhysicsOceanData tdBaseOceanFragment() {
            """;

    /** Iris and Physics Mod are optional. Build a copy so a failed setter cannot leave mismatched stages. */
    public static Object adapt(Object source) throws ReflectiveOperationException {
        Class<?> type = source.getClass();
        if (!"gbuffers_water".equals(type.getMethod("getName").invoke(source))) return source;
        String vertex = stage(source, "getVertexSource");
        if (!vertex.contains("physics_waviness") || vertex.contains(FLOW)) return source;
        String fragment = stage(source, "getFragmentSource");
        if (!stage(source, "getGeometrySource").isEmpty() || !stage(source, "getTessControlSource").isEmpty()
                || !stage(source, "getTessEvalSource").isEmpty()
                || !unique(vertex, VERTEX) || !unique(fragment, FRAGMENT)
                || !vertex.contains("in float physics_waviness;")
                || !fragment.contains("in vec2 physics_fftPosition;")
                || !fragment.contains("uniform vec2 physics_waveOffset;")
                || !fragment.contains("uniform float physics_globalTime;")
                || !fragment.contains("vec3 oceanNormal;") || !fragment.contains("float foam;")
                || !fragment.contains("vec3 normal;") || fragment.contains(FLOW)) {
            System.getLogger(RiverOceanShader.class.getName()).log(System.Logger.Level.INFO,
                    "TD river shader skipped, unsupported ocean program or extra shader stages");
            return source;
        }
        var getter = type.getMethod("getDirectives");
        Object copy = type.getMethod("withDirectiveOverride", getter.getReturnType()).invoke(source, getter.invoke(source));
        if (copy == null || copy == source) return source;
        type.getMethod("setVertexSource", String.class).invoke(copy, vertex.replace(VERTEX, DECODE));
        type.getMethod("setFragmentSource", String.class).invoke(copy, fragment.replace(FRAGMENT, SHADE));
        return copy;
    }

    private static String stage(Object source, String method) throws ReflectiveOperationException {
        var value = (Optional<?>) source.getClass().getMethod(method).invoke(source);
        return value.isPresent() ? (String) value.get() : "";
    }

    private static boolean unique(String text, String function) {
        int at = text.indexOf(function);
        return at >= 0 && at == text.lastIndexOf(function);
    }
}
