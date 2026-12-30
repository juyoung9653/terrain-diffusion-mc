package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class Inputs {
    static Path dir;
    static DataOutputStream open(String name) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(dir.resolve(name)),1<<20));
    }
    static void climate(LocalTerrainProvider.HeightmapData data, int x0, int z0, int h, int w,
                        float[] elevation, float[] slopes, float[] snow, float[] padded, ShoreContext shore,
                        BroadEcologyClimate climate) {
        if (w!=256 || h!=256 || x0 < 0 || x0>=2048 || z0 < -2560 || z0>=-512) return;
        try {
            for(int r=0; r<h; r++) for(int c=0;c<w;c++){
                int z=r+z0,x=c+x0,i=r*w+c,p=(r+1)*(w+2)+c+1;
                boolean small=x>=704 && x<960 && z>=-2176 && z< -1920;
                if (!small && (x%4!=0 || z%4!=0)) continue;
                var b=climate.sample(x,z);
                for(int k=0;k<2;k++){
                    if (k==0 ? (x%4!=0||z%4!=0) : !small) continue;
                    var out=k==0?large:detail;
                    int index=k==0?((z+2560)/4)*512+x/4:(z+2176)*256+x-704;
                    out.position(index*76);
                    out.putInt(x).putInt(z).putFloat(elevation[i]).putFloat(slopes[i]);
                    out.putFloat(b.temperature()).putFloat(b.precipitation()).putFloat(b.elevation());
                    out.putFloat(shore.waterDistanceBlocks(i)).putFloat(shore.openWaterFraction(i));
                    out.putFloat(shore.reliefSlope(i)).putFloat(shore.valleyPotential(i));
                    out.putFloat(shore.marinePotential(i)).putFloat(shore.alpineRelief(i)).putFloat(snow[i]);
                    out.putFloat(padded[p+1]).putFloat(padded[p-1]).putFloat(padded[p+w+2]).putFloat(padded[p-w-2]);
                    out.putInt(HeightConverter.convertToMinecraftHeight(data.heightmap[r][c],2,1)-1);
                }
            }
        } catch(Exception ex){throw new IllegalStateException(ex);}
    }
    static final java.nio.ByteBuffer large=java.nio.ByteBuffer.allocate(512*512*76);
    static final java.nio.ByteBuffer detail=java.nio.ByteBuffer.allocate(256*256*76);
    static void save(String file,int x,int z,int n,int s,java.nio.ByteBuffer buf)throws IOException {
        try(var out=open("../"+file+".bin")){
            for(int a:new int[]{x,z,n,n,s})out.writeInt(a);
            for(int i=0;i<n*n;i++)if(buf.getInt(76*i)!=x+i%n*s||buf.getInt(76*i+4)!=z+i/n*s)throw new IOException("incomplete "+file+" "+i);
            out.write(buf.array());
        }
    }
    public static void main(String[] args)throws Exception {
        dir=Path.of(args[0]);
        PipelineModels.load();PipelineModels.awaitLoad();
        try(var m=PipelineModels.getInstance()){
            var terrain=new LocalTerrainProvider(6625205117135903454L,m,null,1);
            try(var pipeline=terrain.pipeline){
                for(int ri=-4;ri<0;ri++)for(int rj=0;rj<4;rj++){
                    var file="region-"+ri+"-"+rj+".bin";
                    var g=pipeline.get(ri*256-240,rj*256-240,ri*256+496,rj*256+496,true);
                    try(var out=open(file)){
                        for(float[] plane:g)for(float v:plane)out.writeFloat(v);
                    }
                    System.out.println(file+" "+Files.size(dir.resolve(file)));
                }
                for(int z=-1280;z<=-1024;z+=256)for(int x=512;x<=1280;x+=256){
                    var data=terrain.handleUpsampled(z,x,z+256,x+256,2);
                    var t=terrain.handleUpsampled(z-192,x-192,z+448,x+448,2);
                    for(int i=0;i<256;i++)System.arraycopy(data.heightmap[i],0,t.heightmap[i+192],192,256);
                    String file="tile-"+x+"-"+z+".bin";
                    try(var out=open(file)){
                        for(short[] row:t.heightmap)for(short s:row)out.writeShort(s);
                        for(int r=0;r<640;r++)for(int c=0;c<640;c++)out.writeShort(t.wetlandWaterLevels==null?0:t.wetlandWaterLevels[r][c]);
                        for(short[] row:t.heightmap)for(short s:row)out.writeShort(HeightConverter.convertToMinecraftHeight(s,2,1)-1);
                    }
                    System.out.println(file);
                }
                for(int z=-2560;z< -512;z+=256)for(int x=0;x<2048;x+=256) {
                    if(z>=-1280&&z<=-1024&&x>=512&&x<=1280)continue;
                    terrain.handleUpsampled(z,x,z+256,x+256,2);
                }
                save("climate",0,-2560,512,4,large);
                save("snow",704,-2176,256,1,detail);
                System.out.println("complete");
            }
        }
    }
}
