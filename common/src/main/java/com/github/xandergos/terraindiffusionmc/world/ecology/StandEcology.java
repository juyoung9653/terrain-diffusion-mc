package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/** Spatial snapshots, shared by trees, their regeneration and the forest floor. */
final class StandEcology {
    private StandEcology() {}

    static float age(Sample s, long seed, int x, int z, int scale) {
        float stand = broadPatch(seed ^ 0x41474531L, x, z, Math.max(30, 8 * scale));
        float gap = broadPatch(seed ^ 0x41474532L, x, z, 13);
        float stage = .57f * stand + .24f * Habitat.maturity(seed, x, z, scale)
                + .19f * gap + .04f * (s.moisture() - 1) - .04f * s.slope();
        return smooth(.21f, .79f, stage);
    }

    static float density(int biome, float age, float crowding) {
        float retention = switch (biome) {
            case 2 -> .96f;
            case 5 -> .82f;
            case 7 -> .91f;
            case 10 -> .68f;
            case 16 -> .58f;
            case 1, 3, 4, 6, 8, 9, 12, 13, 14, 15, 23 -> 1f;
            default -> -1f;
        };
        if (retention < 0) return 1;
        float gap = smooth(.07f, .22f, age);
        return gap * retention * (1 - .14f * smooth(.58f, .93f, crowding));
    }

    // A regional species pool plus small groups of neighbours and scattered exceptions.
    static Form species(Form nativeForm, Sample s, long seed, int x, int z, int scale) {
        if (nativeForm.wetland() || ForestFloor.draw(seed, x, z, 0x504F4F4CL) < .26f) return nativeForm;
        int size = Math.max(500, 126 * scale);
        float a = score(seed ^ 0x534131L, x, z, size) + .105f;
        float b = score(seed ^ 0x534232L, x, z, size + size / 4) + .04f * (s.moisture() - 1);
        float c = score(seed ^ 0x534333L, x, z, size * 3 / 2) - .04f * (s.moisture() - 1);
        int type = a >= b && a >= c ? 0 : b >= c ? 1 : 2;
        return switch (s.biomeId()) {
            case 1, 2, 3, 13, 23 -> type == 0 ? Form.OAK : type == 1 ? Form.BIRCH
                    : s.temperature() < 13 ? Form.SPRUCE : Form.SPREADING_OAK;
            case 4, 5, 6, 12, 14, 16 -> type == 0 ? Form.SPRUCE : type == 1 || s.temperature() < -4
                    ? Form.PINE : Form.BIRCH;
            case 7, 8 -> type == 0 || s.moisture() < .38f ? Form.ACACIA : Form.OAK;
            case 9, 10 -> type == 0 ? Form.JUNGLE : type == 1 ? Form.OPEN_JUNGLE : nativeForm;
            default -> nativeForm;
        };
    }

    private static float score(long seed, int x, int z, int size) {
        return .61f * broadPatch(seed, x, z, size) + .26f * broadPatch(seed ^ 0x475250L, x, z, 33)
                + .13f * ForestFloor.draw(seed, x, z, 0x53504CL);
    }

    static float herbs(Sample s, long seed, int x, int z, int scale) {
        int width = switch (s.biomeId()) {
            case 3, 6, 8, 15, 17, 18 -> Math.max(104, 34 * scale);
            default -> Math.max(36, 12 * scale);
        };
        float meadow = broadPatch(seed ^ 0x4D4457L, x, z, width);
        float drift = broadPatch(seed ^ 0x48455242L, x, z, 13);
        float tuft = broadPatch(seed ^ 0x54554654L, x, z, 5);
        return .48f * meadow + .34f * drift + .18f * tuft;
    }

    // The v5 tile already contains a halo wider than this entire search. No chunk reads.
    // Sample every block on the near bank and thin out samples further inland.
    static boolean nearWater(OrogenyWaterTile t, int x, int z, int ground, int radius, int rise) {
        if (t == null) return false;
        int cx = x - t.minX, cz = z - t.minZ;
        if (matches(t, cx, cz, ground, rise)) return true;
        for (int r = 1; r <= radius; r += r < 4 ? 1 : r < 16 ? 2 : 4) {
            int step = r < 4 ? 1 : r < 16 ? 2 : 4;
            for (int d = -r; d <= r; d += step) {
                if (r * r + d * d > radius * radius) continue;
                if (matches(t, cx+d, cz-r, ground, rise) || matches(t, cx+d, cz+r, ground, rise)
                        || matches(t, cx-r, cz+d, ground, rise) || matches(t, cx+r, cz+d, ground, rise))
                    return true;
            }
        }
        return false;
    }

    private static boolean matches(OrogenyWaterTile t, int x, int z, int ground, int rise) {
        if (x < 0 || x >= t.width || z < 0 || z >= t.height) return false;
        int water = t.waterY[z][x];
        return water != OrogenyWaterTile.NONE && !t.isLake[z][x] && ground >= water && ground - water <= rise;
    }
}
