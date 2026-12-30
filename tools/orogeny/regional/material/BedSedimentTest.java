package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.EnumMap;

import static com.github.xandergos.terraindiffusionmc.compat.terrainslabs.BedSediment.*;

/** Offline check against full blocks and saved flow vectors, without a Minecraft launch. */
public final class BedSedimentTest {
    private static void require(boolean result) {
        if (!result) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        for (BedSediment slab : new BedSediment[]{SAND, GRAVEL}) {
            BedSediment other = slab == SAND ? GRAVEL : SAND;
            require(acrossStep(slab, other, other) == other);
            require(acrossStep(slab, other, slab) == null);
            require(acrossStep(slab, slab, other) == null);
            require(acrossStep(slab, null, other) == null);
        }
        long seed = 6625205117135903454L;
        for (int i = -160; i <= 160; i++) {
            require(river(seed, i, -i, 2, .8, false) == CLAY);
            require(river(seed, i, -i, 2, .8, true) == GRAVEL);
        }
        var counts = new EnumMap<BedSediment,Integer>(BedSediment.class);
        int bridged = 0;
        var in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line=in.readLine())!=null;) {
            String[] s=line.split(" ");
            if (s[0].equals("river")) {
                int x=Integer.parseInt(s[1]), z=Integer.parseInt(s[2]);
                double speed=Math.hypot(Integer.parseInt(s[3]),Integer.parseInt(s[4]))/127.;
                var material=river(seed,x,z,2,speed,Boolean.parseBoolean(s[5]));
                counts.merge(material,1,Integer::sum);
            } else if (s[0].equals("shore")) {
                BedSediment slab=valueOf(s[1]);
                boolean match=false;
                for(int i=2;i<s.length;i+=2)
                    match |= acrossStep(slab,parse(s[i]),parse(s[i+1]))!=null;
                if (match) bridged++;
            } else throw new AssertionError(line);
        }
        require(counts.size()==3 && counts.values().stream().mapToInt(Integer::intValue).sum()==1185);
        require(bridged>0);
        System.out.println("River grass replacements " + counts + ", submerged shore matches " + bridged);
    }
    private static BedSediment parse(String value) {
        return "-".equals(value) ? null : valueOf(value);
    }
}
