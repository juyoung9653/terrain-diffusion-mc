package dev.juyoung.bettercubiclod;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class CubicConfig {
    private static final ModConfigSpec.BooleanValue VOXY_BRIDGE;
    private static final ModConfigSpec.BooleanValue DEFAULT_CUBIC;
    static final ModConfigSpec SPEC;

    static {
        var builder = new ModConfigSpec.Builder();
        DEFAULT_CUBIC = builder.comment("새 월드에서 Terrain Diffusion의 지형을 유지한 채 큐빅 청크를 사용합니다.")
                .define("defaultCubic", true);
        VOXY_BRIDGE = builder.comment("서버에서 받은 큐브를 Voxy의 원거리 지형에 반영합니다.")
                .define("voxyBridge", true);
        SPEC = builder.build();
    }

    private CubicConfig() {}

    public static boolean defaultCubic() {
        return DEFAULT_CUBIC.get();
    }

    static void save(boolean enabled, boolean bridge) {
        if (enabled == defaultCubic() && bridge == voxyBridgeEnabled()) return;
        DEFAULT_CUBIC.set(enabled);
        VOXY_BRIDGE.set(bridge);
        SPEC.save();
    }

    public static boolean voxyBridgeEnabled() {
        return VOXY_BRIDGE.get();
    }
}
