package com.github.xandergos.terraindiffusionmc.hydrology;
import java.util.*;

public final class MapCheck {
    static long compared;
    static void compare(float[] x, float[] y) {
        if (x==null && y==null) return;
        if (x==null || y==null || x.length!=y.length) throw new AssertionError("array length");
        for(int k=0;k<x.length;k++) if(Float.floatToRawIntBits(x[k])!=Float.floatToRawIntBits(y[k]))
            throw new AssertionError("map float "+k+" "+x[k]+" "+y[k]);
        compared+=x.length*4L;
    }
    public static void main(String[] args) throws Exception {
        int n=736;
        var p=new RiverMap.Params().forScale(RiverCarver.REFERENCE_SCALE,1f);
        var q=new OriginalRiverMap.Params().forScale(RiverCarver.REFERENCE_SCALE,1f);
        p.blockScale=q.blockScale=5;
        for(int round=-1; round<2; round++) {
            for(int side=0;side<2;side++) {
                int i=-496+side*256,j=-240;
                float[][] data=RegionOrder.source(i,j,i+n,j+n);
                RiverMap.Result candidate=null;
                OriginalRiverMap.Result reference=null;
                for(int mode:new int[]{0,1,1,0}) {
                    long t=System.nanoTime();
                    if(mode==0) reference=OriginalRiverMap.computeFull(data[0],data[1],n,n,i,j,q);
                    else candidate=RiverMap.computeFull(data[0],data[1],n,n,i,j,p);
                    long elapsed=System.nanoTime()-t;
                    if(round>=0) System.out.println("MAP "+side+" "+mode+" "+elapsed);
                    if(candidate==null || reference==null) continue;
                    if(!Arrays.equals(candidate.cls,reference.cls) || !Arrays.equals(candidate.downstream,reference.downstream))
                        throw new AssertionError("river class or downstream changed");
                    compared+=5L*n*n;
                    compare(candidate.surface,reference.surface);
                    compare(candidate.elev,reference.elev);
                    compare(candidate.size,reference.size);
                }
            }
        }
        DrainCheck.loaded();
        System.out.println("MAPBYTES "+compared);
        RegionOrder.main(args);
        DrainCheck.loaded();
    }
}
