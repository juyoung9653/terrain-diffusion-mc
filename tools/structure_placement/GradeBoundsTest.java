package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.structure.PlacementGeometry.Rect;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureTerrain.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import static com.github.xandergos.terraindiffusionmc.world.structure.StructureTerrain.key;

/** Offline comparison of slope rejection, reservation admission and terrain influence.
 * Excludes sampling, structure assembly and fingerprint sorting/serialization. */
public final class GradeBoundsTest {
    private static final Rect START=new Rect(-2,-1,2,1);
    private static final Rect WIDE=START.inflate(256);
    private final Map<Long,Column> columns=new HashMap<>();
    private final Long2ObjectOpenHashMap<Column> index=new Long2ObjectOpenHashMap<>();
    private record Result(String rejection, Rect influence, Plan plan) {
        Result(String rejection) { this(rejection,null,null); }
    }
    private static volatile Result sink;

    private void put(int x,int z,int original,int target,boolean checked) {
        var c=new Column(original,target,false,checked,false);
        columns.put(key(x,z),c);
        index.put(key(x,z),c);
    }

    // Frozen pre-change slope loop and two independent protectsGrade passes.
    private Result before(Rect footprint,Rect dependency) {
        for (var e:columns.entrySet()) {
            int x=(int)(e.getKey()>>32),z=(int)(long)e.getKey();
            for (int dx=-2;dx<=2;dx++) for (int dz=-2;dz<=2;dz++) {
                int distance=Math.abs(dx)+Math.abs(dz);
                if (distance==0 || distance>2) continue;
                Column b=index.get(key(x+dx,z+dz)),a=e.getValue();
                if (b!=null && (a.slopeChecked() || b.slopeChecked() || a.original()!=a.target() || b.original()!=b.target())
                        && !PlacementGeometry.slope(a.target(),b.target(),distance))
                    return new Result("slope "+x+","+z+" target="+a.target()+" neighbor="+b.target()+" distance="+distance);
            }
        }
        var plan=new Plan(Collections.unmodifiableMap(new HashMap<>(columns)));
        Rect influence=START;
        for (var e:plan.columns().entrySet()) {
            int x=(int)(e.getKey()>>32),z=(int)(long)e.getKey();
            boolean changed=e.getValue().original()!=e.getValue().target();
            if (!changed && !StructureTerrain.protectsGrade(plan,x,z)) continue;
            var point=new Rect(x,z,x,z);
            if ((changed && !footprint.contains(point)) || !dependency.contains(point)) return new Result("bounds");
        }
        // The descriptor uses sorted keys. Union is order independent, omit sorting in both timings.
        for (var e:plan.columns().entrySet()) {
            int x=(int)(e.getKey()>>32),z=(int)(long)e.getKey();
            if (e.getValue().original()!=e.getValue().target() || StructureTerrain.protectsGrade(plan,x,z))
                influence=influence.union(new Rect(x,z,x,z));
        }
        return new Result(null,influence,plan);
    }

    private Result after(Rect footprint,Rect dependency) {
        var bounds=new GradeBounds(footprint,dependency);
        String[] rejection={null};
        Plan plan=StructureTerrain.finishPlan(columns,index,bounds,(reason,detail)->rejection[0]=reason+" "+detail);
        if (plan==null) return new Result(rejection[0]);
        if (!bounds.fits()) return new Result("bounds");
        Rect grade=bounds.envelope();
        return new Result(null,grade==null ? START : START.union(grade),plan);
    }

    private void compare(Rect footprint,Rect dependency) {
        Result a=before(footprint,dependency), b=after(footprint,dependency);
        if (!a.equals(b)) throw new AssertionError(a+" != "+b);
    }

    private long elapsed(boolean optimized,int count) {
        long t=System.nanoTime();
        for (int i=0;i<count;i++) sink=optimized ? after(WIDE,WIDE) : before(WIDE,WIDE);
        return (System.nanoTime()-t)/count;
    }

    private void benchmark(String name,int count) {
        compare(WIDE,WIDE);
        long[] old=new long[9],now=new long[9];
        for (int i=-6;i<old.length;i++) {
            long first=elapsed(i%2==0,count),second=elapsed(i%2!=0,count);
            if (i<0) continue;
            old[i]=i%2==0 ? second : first;
            now[i]=i%2==0 ? first : second;
        }
        Arrays.sort(old);
        Arrays.sort(now);
        System.out.printf(Locale.ROOT,"%s columns=%d median ns before=%d after=%d ratio=%.3f%n",
                name,columns.size(),old[4],now[4],(double)now[4]/old[4]);
    }

    public static void main(String[] args) {
        for (int radius:new int[]{0,1,2,12,32}) {
            var lookup=new PlacementGeometry.BlendLookup(radius);
            for (int x=-38;x<=38;x++) for (int z=-38;z<=38;z++) {
                lookup.move(x,z);
                for (int version:new int[]{9,10}) {
                    int d=lookup.distance(START,version);
                    if (d!=PlacementGeometry.terrainBlendDistance(START,x,z,radius,version))
                        throw new AssertionError("blend distance mismatch "+x+","+z);
                    if (version==10 && radius>0 && (d<=1 || START.distance(x,z)<=1) && d!=START.distance(x,z))
                        throw new AssertionError("incorrect level rim "+x+","+z);
                }
            }
        }
        var random=new Random(20270101);
        var test=new GradeBoundsTest();
        test.compare(WIDE,WIDE);
        test.put(-9,-6,64,64,true); // isolated unchanged path outside the changed footprint
        test.compare(START,WIDE);
        test.put(-11,-6,64,64,false); // exactly two steps
        test.put(-11,-7,64,64,false); // not transitive
        test.compare(START,WIDE);
        test.compare(WIDE,new Rect(-11,-6,0,0));
        test.compare(WIDE,new Rect(-10,-6,0,0));
        test.put(9,6,63,64,false);
        test.compare(START,WIDE);
        test.put(9,7,67,67,false); // slope rejection must precede bounds rejection
        test.compare(START,START);
        for (int i=0;i<400;i++) {
            test=new GradeBoundsTest();
            for (int j=0;j<120;j++) test.put(random.nextInt(19)-9,random.nextInt(19)-9,
                    random.nextInt(6)==0 ? 63 : 64,i%4==0 && random.nextBoolean() ? 67 : 64,random.nextInt(9)==0);
            test.compare(START.inflate(random.nextInt(12)),START.inflate(random.nextInt(12)));
            test.compare(WIDE,WIDE);
        }
        System.out.println("PASS 807 grade bounds comparisons");
        if (!List.of(args).contains("--benchmark")) return;
        test=new GradeBoundsTest();
        for (int x=-32;x<32;x++) for (int z=-32;z<32;z++)
            test.put(x,z,Math.abs(z)<4 ? 63 : 64,64,Math.abs(x)<4);
        test.benchmark("accepted",4);
        test.put(24,11,67,67,true);
        test.benchmark("slope rejection",20);
    }
}
