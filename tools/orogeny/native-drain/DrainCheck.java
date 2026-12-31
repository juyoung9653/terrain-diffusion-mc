package com.github.xandergos.terraindiffusionmc.hydrology;
import java.util.*;
public final class DrainCheck {
    static int sink;
    static long cells,bytes;
    static int cases;
    record Terrain(int h,int w,float[] height,float[] runoff,float[] guide,boolean[] sinks,int type) {
        static Terrain create(int h,int w,int type,Random rng) {
            float[] heights=new float[h*w],runoff=new float[h*w],guide=new float[h*w];
            boolean[] sinks=new boolean[h*w];
            for(int k=0;k<h*w;k++){
                int x=k%w-w/2,z=k/w-h/2;
                float slope=x*.625f+z*.25f;
                float wave=(float)(Math.sin(x*.03)*4+Math.cos(z*.11)*3);
                heights[k]=switch(type){
                    case 0 -> 500+slope+wave;
                    case 1 -> 5+wave+.008f*(x*x+z*z);
                    case 2 -> slope+wave;
                    case 3 -> -500+slope+wave;
                    case 4 -> 99f;
                    case 5 -> Math.copySign(rng.nextFloat()*Float.MIN_NORMAL,(k%3-1));
                    case 6 -> 65536+Math.round(2*rng.nextFloat());
                    case 7 -> (x+z)*.375f+(k%2==0?Math.nextDown(.375f):.375f)*x+35f;
                    case 8 -> rng.nextFloat()*6400-4400;
                    case 9 -> k%13==0?Float.NaN:k%5==0?Float.POSITIVE_INFINITY:k%11==0?Float.NEGATIVE_INFINITY:slope;
                    case 10 -> (k%5==0?-0f:0f);
                    case 11 -> x*.000001f+z+35f;
                    case 12 -> x*.999999f+z+35f;
                    default -> rng.nextFloat()*20-9;
                };
                runoff[k]=rng.nextFloat()*5-.3f;
                guide[k]=.75f*wave+1.5f*rng.nextFloat();
                sinks[k]=type%3==1 && k%97==1;
            }
            return new Terrain(h,w,heights,runoff,guide,sinks,type);
        }
        void check(boolean edges,boolean guided,boolean route,float sea) {
            float[] g=guided?guide:null;
            int i=route?-126493:Integer.MIN_VALUE;
            var base=OriginalDrainage.compute(height,runoff,h,w,sea,edges,sinks,i,38045,g);
            var modified=DrainageNetwork.compute(height,runoff,h,w,sea,edges,sinks,i,38045,g);
            if(!Arrays.equals(base.downstream,modified.downstream))throw new AssertionError("downstream "+type);
            if(!Arrays.equals(base.inDepression,modified.inDepression))throw new AssertionError("depressions "+type);
            bytes+=(long)h*w*5;
            compare(base.filled,modified.filled);
            compare(base.discharge,modified.discharge);
            compare(base.limitedDischarge(runoff,224),modified.limitedDischarge(runoff,224));
            if (route) {
                var ore=OriginalDrainage.forRivers(height,h,w,sinks,i,38045,g);
                var neo=DrainageNetwork.forRivers(height,h,w,sinks,i,38045,g);
                if (!Arrays.equals(ore.downstream,neo.downstream))throw new AssertionError("actual downstream "+type);
                if (!Arrays.equals(ore.inDepression,neo.inDepression))throw new AssertionError("actual depression "+type);
                bytes+=(long)h*w*5;
                compare(ore.filled,neo.filled);
                compare(ore.limitedDischarge(runoff,224),neo.limitedDischarge(runoff,224));
            }
            cases++;
            cells+=(long)h*w;
        }
        void compare(float[] a,float[] b) {
            if(a.length!=b.length)throw new AssertionError("length "+type);
            for(int i=0;i<a.length;i++)
                if(Float.floatToRawIntBits(a[i])!=Float.floatToRawIntBits(b[i]))throw new AssertionError(type+" mismatch at "+i+" "+a[i]+" "+b[i]);
            bytes+=a.length*4L;
        }
        void timed(int mode,int round) {
            long t=System.nanoTime();
            int[] output;
            float[] flow;
            long split;
            if(mode==0) {
                var net=OriginalDrainage.forRivers(height,h,w,sinks,-126493,38045,guide);
                split=System.nanoTime();
                output=net.downstream;
                flow=net.limitedDischarge(runoff,224);
            } else {
                var net=DrainageNetwork.forRivers(height,h,w,sinks,-126493,38045,guide);
                split=System.nanoTime();
                output=net.downstream;
                flow=net.limitedDischarge(runoff,224);
            }
            long elapsed=System.nanoTime()-t;
            sink+=output[output.length/2]+Float.floatToRawIntBits(flow[flow.length/2]);
            if(round>=0)System.out.println("TIME "+type+" "+mode+" "+(split-t)+" "+elapsed);
        }
    }
    static void loaded() throws Exception {
        var cl=Class.forName(DrainageNetwork.class.getName()+"$NativeFacets");
        var enabled=cl.getDeclaredField("enabled");
        enabled.setAccessible(true);
        if (!enabled.getBoolean(null)) throw new AssertionError("Native path was disabled");
    }
    static void extreme(Random rng) {
        for(int q=0;q<92;q++) {
            int h=95+q%13,w=107+q%23,n=h*w;
            float[] e=new float[n],g=new float[n];
            for(int i=0;i<n;i++) {
                int x=i%w,z=i/w;
                e[i]=switch(q%7) {
                    case 0 -> 1000f+x*1.0000001f+z;
                    case 1 -> Math.scalb(1+rng.nextFloat(),rng.nextInt(210)-145);
                    case 2 -> 155f + (x*3+z*7)%11;
                    case 3 -> 777f + 0.13299f*x - 0.03f*z;
                    case 4 -> 390f + (float)Math.sin(x*0.03)*180+z*3.1f;
                    case 5 -> 151f + x;
                    default -> 20f + rng.nextFloat()*6f;
                };
                g[i]=switch(q%6) {
                    case 0 -> q%12==0 ? -0f : 0f;
                    case 1 -> Math.scalb(rng.nextFloat(),rng.nextInt(160)-80);
                    case 2 -> x/2.2f;
                    default -> rng.nextFloat()*3f-1;
                };
            }
            int z=q%2==0?Integer.MAX_VALUE-5:rng.nextInt(),x=rng.nextInt();
            var a=OriginalDrainage.forRivers(e,h,w,null,z,x,g);
            var b=DrainageNetwork.forRivers(e,h,w,null,z,x,g);
            int diff=Arrays.mismatch(a.downstream,b.downstream);
            if(diff>=0)throw new AssertionError("extreme "+q+" index "+diff+" "+a.downstream[diff]+" "+b.downstream[diff]);
            cells+=n;bytes+=4L*n;cases++;
        }
    }
    public static void main(String[] args) throws Exception {
        Random rng=new Random(21036466L);
        for(int shape=0;shape<5;shape++)for(int type=0;type<14;type++){
            int h=new int[]{1,1,19,59,101}[shape],w=new int[]{1,12,2,65,88}[shape];
            Terrain site=Terrain.create(h,w,type,rng);
            site.check(true,true,true,0f);
            site.check(false,false,true,-150f);
            site.check(false,true,false,-20f);
            site.check(true,false,false,5f);
        }
        for(int k=0;k<60;k++)
            Terrain.create(3+rng.nextInt(90),3+rng.nextInt(90),rng.nextInt(14),rng)
                .check(rng.nextBoolean(),rng.nextBoolean(),true,rng.nextFloat()*400-330);
        var sites=new ArrayList<Terrain>();
        for(int type=0;type<4;type++){
            var site=Terrain.create(736,736,type,rng);
            site.check(true,true,true,0);
            sites.add(site);
        }
        extreme(rng); loaded();
        System.out.println("EXACT "+cases+" "+cells+" "+bytes);
        for(int round=-1;round<3;round++)
            for(int mode:new int[]{0,1,1,0})
                for(Terrain site:sites)site.timed(mode,round);
        loaded();
        System.out.println("PASS "+sink);
    }
}
