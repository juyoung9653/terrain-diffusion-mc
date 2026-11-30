package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.LinkedHashSet;
import java.util.Set;

public final class RegionalCaveBiomeTest {
    public static void main(String[] args) {
        long seed = -1635832351298970580L;
        var regions = TerralithBiomeClassifier.CaveRegions.forSeed(seed);
        var again = TerralithBiomeClassifier.CaveRegions.forSeed(seed);
        var other = TerralithBiomeClassifier.CaveRegions.forSeed(seed ^ (1L << 46));
        var relabeled = new TerralithBiomeClassifier.CaveRegions(seed, regions.sites(), other.variants());
        var moved = new TerralithBiomeClassifier.CaveRegions(seed, other.sites(), regions.variants());
        require(regions.equals(again) && regions.sites() != other.sites() && regions.variants() != other.variants(),
                "seed/high bits/independent fields");
        Set<Short> upper = new LinkedHashSet<>(), deep = new LinkedHashSet<>();
        int variantChanges = 0, siteChanges = 0;
        for (int x = -1100; x < 900; x += 23) for (int z = -300; z <= 300; z += 43) {
            short a = cave(x, 38, z, false, 1, regions);
            upper.add(a);
            if (a != cave(x, 38, z, false, 1, relabeled)) variantChanges++;
            if (a != cave(x, 38, z, false, 1, moved)) siteChanges++;
            short d = cave(x, -123, z, true, 1, regions);
            deep.add(d);
            for (int scale = 1; scale <= 6; scale++)
                require(d == cave(x*scale, 63+(-123-63)*scale, z*scale, true, scale, again),
                        "deep field differs across scale");
        }
        require(variantChanges > 500 && siteChanges > 50 && upper.size() >= 8 && deep.size() == 4,
                "weighted provinces lost coverage: "+variantChanges+"/"+siteChanges+"/"+upper+"/"+deep);
        require(cave(-36,-61,17,false,3,regions) == 0, "ordinary bedrock cutoff");
        require(TerralithBiomeClassifier.selectCave(0,38,0,48,(short)44,false,2,regions)==0, "shallow override");
        require(TerralithBiomeClassifier.selectCave(0,15,0,47,(short)0,false,3,regions)==0, "ocean fallback");
        for (int z = -90; z <= 90; z += 3) {
            short old = TerralithBiomeClassifier.selectCave(-15, 37, z, 147, (short)44);
            short compat = TerralithBiomeClassifier.selectCave(-15, 37, z, 147, (short)44, false, 4);
            require(old == compat, "legacy overload");
        }
        System.out.println("PASS world-seeded cave Voronoi sites and weighted choices, depth/ocean fallback, six scales");
    }

    private static short cave(int x, int y, int z, boolean deep, int scale, TerralithBiomeClassifier.CaveRegions r) {
        return TerralithBiomeClassifier.selectCave(x,y,z,63+(151-63)*scale,(short)44,deep,scale,r);
    }
    private static void require(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
}
