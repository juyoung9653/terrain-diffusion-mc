package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.HabitatClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/** Predict eligible surface quart columns assuming one registered biome per regional tag. */
public final class HabitatSites {
    private record Grid(Path path, int x, int z, int n) {
        Grid(String[] args, int i) {
            this(Path.of(args[i]),Integer.parseInt(args[i+1]),Integer.parseInt(args[i+2]),Integer.parseInt(args[i+3]));
        }
        float[][] read(int count) throws IOException {
            var data=ByteBuffer.wrap(Files.readAllBytes(path)).asFloatBuffer();
            if (data.remaining()!=count*n*n) throw new IOException("Wrong dimensions " + path);
            float[][] out=new float[count][n*n];
            for (var array:out) data.get(array);
            return out;
        }
    }

    public static void main(String[] args) throws IOException {
        long seed=Long.parseLong(args[0]);
        Grid raw=new Grid(args,1);
        var coarse=raw.read(4);
        // RangeSurvey stores metres. The broad climate constructor expects signed roots.
        for (int i=0;i<coarse[0].length;i++)
            coarse[0][i]=Math.copySign((float)Math.sqrt(Math.abs(coarse[0][i])), coarse[0][i]);
        for (int a=5; a<args.length; a+=4) {
            var site=new Grid(args,a);
            var climate=new BroadEcologyClimate(coarse[0],coarse[2],coarse[3],new float[raw.n*raw.n],
                    raw.z,raw.x,raw.n,raw.n,site.z,site.x,site.z+site.n,site.x+site.n,1,256);
            int pad=RealisticTerrain.HALO, stride=site.n+2*pad;
            String name=site.path.getFileName().toString().replace("-3.f32","");
            var saved=new Grid(site.path.resolveSibling(name+"-input.f32"),site.x-pad,site.z-pad,stride).read(3);
            float[] h=site.read(1)[0];
            var samples=HabitatClimate.samples(seed,site.x,site.z,site.n,h,climate);
            for (int p=0; p<samples.length; p++) {
                var s=samples[p];
                if (s==null) continue;
                int x=site.x+p%site.n, z=site.z+p/site.n, k=(p/site.n+pad)*stride+p%site.n+pad;
                var b=climate.sample(x,z);
                float temp=b.temperature()-.006f*(Math.max(0,saved[0][k])-b.elevation());
                if (!(Math.abs(temp-saved[1][k])<.01f && Math.abs(Math.max(0,b.precipitation())-saved[2][k])<.1f))
                    throw new IOException("Climate mismatch "+name+" at "+x+","+z);
                if (Boolean.getBoolean("td.audit.stands")) continue;
                var habitat=RegionalHabitats.forBiome(s.biomeId());
                if (habitat==null || h[p]<100 || s.temperature()>14 && h[p]<500) continue;
                float weight=habitat.suitability(s,(short)h[p]);
                if (RegionalHabitats.index(seed,x,z,1,1,weight)<0) continue;
                System.out.println(name+" "+x+" "+z+" "+habitat.path+" "+(62+(int)(h[p]/30))
                        +" "+s.biomeId()+" "+s.temperature()+" "+b.precipitation()+" "+s.treeCover()
                        +" "+s.slope()+" "+weight);
            }
            if (Boolean.getBoolean("td.audit.stands"))
                com.github.xandergos.terraindiffusionmc.world.ecology.StandSurvey.examine(
                        name,seed,site.x,site.z,site.n,h,samples);
        }
    }
}
