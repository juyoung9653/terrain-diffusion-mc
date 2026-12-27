package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import java.util.Locale;

/** Compare stand choices on the same native quart columns. No block or survival checks. */
public final class StandSurvey {
    private StandSurvey() {}

    public static void examine(String name, long seed, int x0, int z0, int n, float[] h, Sample[] samples) {
        short[][] rounded = new short[n][n];
        for (int i=0; i<h.length; i++) rounded[i/n][i%n]=(short)h[i];
        int tested=0, frost=0, cloud=0, dry=0, meadow=0, soil=0, plants=0, exchanges=0;
        double scrub=0, baseline=0, current=0;
        for (int i=0; i<samples.length; i++) {
            Sample s=samples[i];
            if (s==null) continue;
            int x=x0+i%n, z=z0+i/n;
            var wet=WetlandEcology.weights(s);
            if (wet.total()>=.05f) continue;
            var slope=Hillslope.at(rounded,i%n,i/n,30);
            float height=rounded[i/n][i%n];
            var stand=StandClimate.at(s,height,slope,seed,x,z,1);
            if (stand==null) continue;
            tested++;
            if (stand.winter()>.5f) frost++;
            if (stand.cloud()>.5f) cloud++;
            if (stand.scrub()>.5f) dry++;
            if (stand.meadow()>.5f) meadow++;
            float age=Habitat.maturity(seed,x,z,1);
            float prior=CanopyPolicy.baseChance(s,wet,height,seed,x,z,1)*Habitat.density(age,s);
            baseline+=prior*CanopyPolicy.alpineFactor(s,height,false);
            current+=CanopyPolicy.shelteredChance(prior, stand.treeChance(prior),
                    stand.survival(), stand.winter(), stand.wind(), stand.clearing());
            scrub+=stand.scrubChance();
            var floor=FeatureEcologyMath.surfaceMaterial(s.temperature(),s.moisture(),s.slope(),s.treeCover(),
                    height,seed,x,z,1);
            if (floor!=stand.soil(floor)) soil++;
            var kind=Understory.colony(s,wet,height,seed,x,z,true);
            if (kind==GroundcoverKind.NONE) continue;
            plants++;
            float draw=(FeatureEcologyMath.decorationSeed(seed,x,z,0x464C4F4F52L)>>>40)*0x1.0p-24f;
            if (kind!=stand.understory(kind,draw)) exchanges++;
        }
        System.out.printf(Locale.ROOT,"%s eligible=%d winter=%d cloud=%d scrub=%d meadow=%d soil=%d "
                +"plants=%d/%d treeWeight=%.1f->%.1f shrubWeight=%.1f%n",
                name,tested,frost,cloud,dry,meadow,soil,exchanges,plants,baseline,current,scrub);
    }
}
