package dev.juyoung.cubicsurface;

import java.util.function.IntBinaryOperator;

public final class SparseSkyPayload {
    private SparseSkyPayload() {}

    public static byte[] encode(IntBinaryOperator inheritedLight) {
        byte[] plane = new byte[128];
        boolean anyLight = false;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x += 2) {
                int a = inheritedLight.applyAsInt(x, z);
                int b = inheritedLight.applyAsInt(x + 1, z);
                byte packed = (byte) (a | (b << 4));
                plane[z * 8 + x / 2] = packed;
                anyLight |= packed != 0;
            }
        }
        if (!anyLight) return new byte[0];

        byte[] data = new byte[2048];
        for (int y = 0; y < 16; y++) {
            System.arraycopy(plane, 0, data, y * plane.length, plane.length);
        }
        return data;
    }
}
