package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;

/** Single exposed mineral cap. Depth zero is dry land, depths 1–4 are the surf zone. */
final class CoastalSubstrate {
    enum Zone { BEACH, ROCK, SHINGLE, TEMPERATE, COLD }
    enum Material { KEEP, GRAVEL, STONE, ANDESITE, SAND }

    private CoastalSubstrate() { }

    static boolean matchesRiverBed(int bedY, int depth, int riverBedY, int riverWaterY) {
        return depth > 0 && bedY == riverBedY && bedY + depth == riverWaterY;
    }

    /** TD shore labels are per column. Do not infer substrate from a displaced quart biome. */
    static Material independent(short id, float rock, float gravel, int depth, long seed, int x, int z) {
        if (depth < 0 || depth > 4) return Material.KEEP;
        if (id == ShoreClassifier.SHINGLE) return Material.GRAVEL;
        if (depth == 0 && (id == ShoreClassifier.BEACH || id == ShoreClassifier.SNOWY_BEACH)) return Material.SAND;
        if (id >= 0 || id <= ShoreClassifier.DEEP_FROZEN) return Material.KEEP;
        return independent(id, rock, gravel, depth, bank(seed, x, z), seam(seed, x, z));
    }

    private static Material independent(short id, float rock, float gravel, int depth, float bank, float seam) {
        if (id == ShoreClassifier.SHINGLE) return Material.GRAVEL;
        if (id == ShoreClassifier.STONY_SHORE) return select(Zone.ROCK, rock, gravel, depth, bank, seam);
        if (id == ShoreClassifier.BEACH || id == ShoreClassifier.SNOWY_BEACH) {
            var cap = select(Zone.BEACH, rock, gravel, depth, bank, seam);
            return cap == Material.KEEP ? Material.SAND : cap;
        }
        if (depth == 0) return Material.KEEP;
        return switch (id) {
            case ShoreClassifier.WARM, ShoreClassifier.LUKEWARM -> {
                var bar = select(Zone.BEACH, rock, gravel, depth, bank, seam);
                yield bar == Material.KEEP ? Material.SAND : bar;
            }
            case ShoreClassifier.TEMPERATE -> {
                var bar = select(Zone.TEMPERATE, rock, gravel, depth, bank, seam);
                yield bar == Material.KEEP ? Material.SAND : bar;
            }
            case ShoreClassifier.COLD, ShoreClassifier.FROZEN -> select(Zone.COLD, rock, gravel, depth, bank, seam);
            default -> Material.KEEP;
        };
    }

    /** Moving the surf edge must not move a river bed or the deep-ocean substrate.
     * A supply of loose rock and a steeper shelf carry the bar farther offshore.
     * Use continuous patches along shore so neighbouring columns form a bar. */
    static Material shelf(short id, float rock, float gravel, int depth, float slope,
                          long seed, int x, int z) {
        if (depth < 3) return independent(id, rock, gravel, depth, seed, x, z);
        if (depth > 6 || id <= ShoreClassifier.DEEP_FROZEN || id >= 0) return Material.KEEP;
        float bank = bank(seed, x, z);
        float supply = Math.min(1f, (rock + gravel) * 3f);
        float reach = 2.4f + 3.2f * bank + .75f * supply + .65f * Math.min(1f, slope * 2f);
        if (depth > reach) return Material.KEEP;
        float seam = seam(seed, x, z);
        // Spread the old four waterline samples across this particular apron.
        int exposureDepth = Math.clamp(Math.round(4f * depth / reach), 2, 4);
        return independent(id, rock, gravel, exposureDepth, bank, seam);
    }

    private static float bank(long seed, int x, int z) {
        return FeatureEcologyMath.broadPatch(seed ^ 0x5245454642414e4bL, x, z, 13);
    }

    private static float seam(long seed, int x, int z) {
        return FeatureEcologyMath.broadPatch(seed ^ 0x5348494e474c45L, x, z, 5);
    }

    static Material select(Zone zone, float rock, float gravel, int depth, long seed, int x, int z) {
        if (depth < 0 || depth > 4) return Material.KEEP;
        return select(zone, rock, gravel, depth, bank(seed, x, z), seam(seed, x, z));
    }

    private static Material select(Zone zone, float rock, float gravel, int depth, float bank, float seam) {
        // Shore supply fades toward open water. The local terrain owns the
        // core, but the waterline need not trace the edge of a biome cell.
        if (zone == Zone.SHINGLE) return Material.GRAVEL;
        if (zone == Zone.ROCK || rock + gravel > .02F + .025F * depth + .065F * (1 - bank)) {
            if (zone != Zone.ROCK && gravel >= rock * (.55F + .45F * seam)) return Material.GRAVEL;
            if (seam < .24F) return Material.GRAVEL;
            return seam > .63F ? Material.ANDESITE : Material.STONE;
        }
        if (depth == 0 || zone == Zone.BEACH) return Material.KEEP;
        float exposure = .65F * bank + .35F * seam;
        // Leave a sand matrix with occasional gravel bars in temperate water.
        // On the cold shelf, reveal ledges through the existing shingle instead.
        if (zone == Zone.TEMPERATE) return exposure > .71F ? Material.GRAVEL : Material.KEEP;
        if (exposure > .56F) return seam > .55F ? Material.ANDESITE : Material.STONE;
        return exposure > .34F ? Material.GRAVEL : Material.KEEP;
    }
}
