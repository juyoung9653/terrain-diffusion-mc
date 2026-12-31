package com.github.xandergos.terraindiffusionmc.hydrology;

import java.io.*;
import java.util.*;

public final class RegionOrder {
    static final int SIDE=256, SCALE=5, TILE=640;
    static final int[][] KEYS={{-1,-1},{-1,0},{0,-1},{0,0}};
    static float terrain(int z,int x) {
        // Two slopes descending into a winding valley. All coordinates are global.
        double valley=4.0*Math.sin(z*.041);
        return (float)(180+z*.31+Math.abs(x-valley)*1.2);
    }
    static float[][] source(int i0,int j0,int i1,int j1) {
        int n=(i1-i0)*(j1-j0);
        if(i1-i0!=736 || j1-j0!=736)throw new AssertionError("extent");
        float[] elevation=new float[n],climate=new float[5*n];
        for(int z=i0;z<i1;z++)for(int x=j0;x<j1;x++){
            int k=(z-i0)*(j1-j0)+(x-j0);
            elevation[k]=terrain(z,x);
            climate[k]=16f;
            climate[n+k]=5f;
            climate[2*n+k]=3400f;
            climate[3*n+k]=.3f;
        }
        return new float[][]{elevation,climate};
    }
    static void ints(DataOutputStream out,int[] a)throws IOException{
        out.writeInt(a==null?-1:a.length);
        if(a!=null)for(int v:a)out.writeInt(v);
    }
    static void floats(DataOutputStream out,float[] a)throws IOException{
        out.writeInt(a==null?-1:a.length);
        if(a!=null)for(float v:a)out.writeInt(Float.floatToRawIntBits(v));
    }
    static byte[] run(int[] order)throws Exception{
        var params=new RiverMap.Params().forScale(RiverCarver.REFERENCE_SCALE,1f);
        params.blockScale=SCALE;
        var svc=new RiverService(SIDE,params.flowSteps+16,params);
        List<String> reads=new ArrayList<>();
        RiverService.Source source=(a,b,c,d)->{
            reads.add(a+","+b);
            return source(a,b,c,d);
        };
        for(int k:order)svc.region(KEYS[k][0],KEYS[k][1],source);
        var bytes=new ByteArrayOutputStream();
        int rivers=0,water=0;
        try(var out=new DataOutputStream(bytes)) {
            for(var key:KEYS){
                var r=svc.region(key[0],key[1],source);
                out.write(r.cls);
                for(byte type:r.cls)if(type>=RiverMap.STREAM&&type<=RiverMap.MAIN)rivers++;
                ints(out,r.downstream);
                floats(out,r.surface); floats(out,r.elev); floats(out,r.temp); floats(out,r.precip); floats(out,r.size);
                ints(out,r.lakeComp); ints(out,r.lakeAnchorI); ints(out,r.lakeAnchorJ);
                if(r.lakeComplete!=null)for(boolean v:r.lakeComplete)out.writeBoolean(v);
            }
            short[][] ground=new short[TILE][TILE];
            for(int z=0;z<TILE;z++)for(int x=0;x<TILE;x++)
                ground[z][x]=(short)Math.floor(terrain(Math.floorDiv(z-TILE/2,SCALE),Math.floorDiv(x-TILE/2,SCALE)));
            var t=RiverCarver.apply(ground,-TILE/2,-TILE/2,SCALE,m->62+Math.floorDiv(m,6),
                svc.regionSize(),svc.trust(),(i,j)->svc.region(i,j,source));
            if(t==null || rivers==0)throw new AssertionError("control lacks a channel");
            for(int z=0;z<TILE;z++)for(int x=0;x<TILE;x++){
                if(t.waterY[z][x]!=OrogenyWaterTile.NONE)water++;
                out.writeShort(t.surfaceY[z][x]);out.writeShort(t.waterY[z][x]);
                out.writeBoolean(t.isLake[z][x]);out.writeBoolean(t.nearMouth[z][x]);
                out.writeByte(t.downstreamX[z][x]);out.writeByte(t.downstreamZ[z][x]);
                out.writeInt(Float.floatToRawIntBits(t.channelWidth[z][x]));
                out.writeInt(Float.floatToRawIntBits(t.channelOffset[z][x]));
                out.writeShort(ground[z][x]);
            }
        }
        if(water==0 || reads.size()!=4)throw new AssertionError("water="+water+" requests="+reads);
        System.out.println("ORDER "+Arrays.toString(order)+" requests="+reads+" rivers="+rivers+" water="+water);
        return bytes.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        byte[] first=run(new int[]{0,1,2,3});
        byte[] reverse=run(new int[]{3,2,1,0});
        if(!Arrays.equals(first,reverse))throw new AssertionError("order mismatch at "+Arrays.mismatch(first,reverse));
        System.out.println("PASS "+first.length+" "+HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(first)));
    }
}
