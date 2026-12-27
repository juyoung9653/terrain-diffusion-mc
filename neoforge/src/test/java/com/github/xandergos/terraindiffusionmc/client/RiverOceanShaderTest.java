package com.github.xandergos.terraindiffusionmc.client;

import java.util.Optional;

/** Standalone with JDK 21, RiverOceanShader and RiverOceanMesh. */
public final class RiverOceanShaderTest {
    public static final class Program {
        String name = "gbuffers_water";
        String vertex, fragment, extra = "";
        boolean fail;
        public Program(String vertex, String fragment) {
            this.vertex = vertex;
            this.fragment = fragment;
        }
        public String getName() { return name; }
        public Optional<String> getVertexSource() { return Optional.ofNullable(vertex); }
        public Optional<String> getFragmentSource() { return Optional.ofNullable(fragment); }
        public Optional<String> getGeometrySource() { return Optional.empty(); }
        public Optional<String> getTessControlSource() { return Optional.of(extra); }
        public Optional<String> getTessEvalSource() { return Optional.empty(); }
        public String getDirectives() { return "test"; }
        public Program withDirectiveOverride(String directives) {
            var copy = new Program(vertex, fragment);
            copy.fail = fail;
            return copy;
        }
        public void setVertexSource(String source) { vertex = source; }
        public void setFragmentSource(String source) {
            if (fail) throw new IllegalArgumentException();
            fragment = source;
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        // Exhaust every signed byte divisor, not just this fixture's range of 32.
        for (int range = 1; range <= 127; range++) {
            for (int i = 0; i <= range; i++)
                check(decode(1f - (float) i / range) == -1, "ocean collision");
        }
        check(decode(-1f) == -1, "falling water");
        for (int x = -127; x <= 127; x++) for (int z = -127; z <= 127; z++) {
            int vector = RiverOceanMesh.pack(64, x / 127., z / 127.) & 65535;
            int expected = x * x + z * z >= 14 * 14 ? vector : -1;
            check(decode(RiverOceanMesh.factor(1f, vector)) == expected, "direction or estuary");
        }
        var p = new Program("in float physics_waviness; vec3 physics_oceanVertex(const in vec3 position) {",
                "in vec2 physics_fftPosition; uniform vec2 physics_waveOffset; uniform float physics_globalTime; "
                        + "vec3 oceanNormal; vec3 normal; float foam; PhysicsOceanData physics_oceanFragment() {");
        var patched = (Program) RiverOceanShader.adapt(p);
        check(patched != p && patched.vertex.contains("out vec3 tdRiverCurrent")
                && patched.fragment.contains("in vec3 tdRiverCurrent"), "stage pair");
        check(RiverOceanShader.adapt(patched) == patched, "idempotence");
        p.name = "shadow_water";
        check(RiverOceanShader.adapt(p) == p, "shadows untouched");
        p.name = "gbuffers_water";
        p.extra = "tessellation";
        check(RiverOceanShader.adapt(p) == p, "unsupported interface");
        p.extra = "";
        p.fail = true;
        try {
            RiverOceanShader.adapt(p);
            throw new AssertionError("expected setter failure");
        } catch (java.lang.reflect.InvocationTargetException expected) {
            check(!p.vertex.contains("tdRiverCurrent"), "no partial patch");
        }
        p.fragment = null;
        check(RiverOceanShader.adapt(p) == p, "missing fragment");
        System.out.println("PASS RiverOceanShaderTest");
    }

    private static int decode(float w) {
        float code = w * 134217728f - 65536f;
        return code >= 0 && code < 65536 && code == (int) code ? (int) code ^ 0x8080 : -1;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
