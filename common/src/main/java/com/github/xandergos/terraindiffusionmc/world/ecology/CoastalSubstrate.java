package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Single exposed mineral cap. Depth zero is dry land, depths 1–4 are the surf zone. */
final class CoastalSubstrate {
    enum Zone { BEACH, ROCK, SHINGLE, TEMPERATE, COLD }
    enum Material { KEEP, GRAVEL, STONE, ANDESITE }

    private CoastalSubstrate() { }

    static boolean matchesRiverBed(int bedY, int depth, int riverBedY, int riverWaterY) {
        return depth > 0 && bedY == riverBedY && bedY + depth == riverWaterY;
    }

    static Material select(Zone zone, float rock, float gravel, int depth, long seed, int x, int z) {
        if (depth < 0 || depth > 4) return Material.KEEP;
        float bank = FeatureEcologyMath.broadPatch(seed ^ 0x5245454642414e4bL, x, z, 13);
        float seam = FeatureEcologyMath.broadPatch(seed ^ 0x5348494e474c45L, x, z, 5);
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
