package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Profile 3 at scale 1, 30 metres/block. Predict mineral faces, not final blocks. */
public final class GeologySites {
    private static final String[] LABELS = {"salt", "sulfur", "gypsum", "pool"};
    private static final float METRES = 30;
    private static final int FLOOR = Integer.getInteger("td.floor", -64);

    private record Grid(Path path, int x, int z, int n) {
        Grid(String[] args, int i) {
            this(Path.of(args[i]), Integer.parseInt(args[i+1]), Integer.parseInt(args[i+2]), Integer.parseInt(args[i+3]));
        }

        float[][] read(int count) throws IOException {
            var values = ByteBuffer.wrap(Files.readAllBytes(path)).asFloatBuffer();
            if (values.remaining() != count * n * n) throw new IOException("Unexpected shape " + path);
            float[][] out = new float[count][n*n];
            for (float[] plane : out) values.get(plane);
            return out;
        }
    }

    private static final class Chunk {
        final int x,z,top;
        final int[] counts = new int[4];
        final int[] robust = new int[3];
        final String[] examples = new String[4];
        Chunk(int x, int z, int top) { this.x = x; this.z = z; this.top = top; }

        void hit(int i, int wx, int y, int wz, float temp, float depth, int ground, int waterY) {
            // Evaporites clear their depth limit by >5m. Sulfur is >5 blocks above the water.
            if ((i==0 && depth>37) || (i==2 && depth>25) || (i==1 && y>waterY+5)) robust[i]++;
            if (counts[i]++ == 0)
                examples[i] = String.format("(%d,%d,%d) temp=%.2f depth=%.2f ground=%d water=%d",
                        wx,y,wz,temp,depth,ground,waterY);
        }
    }

    private static float smooth(float a, float b, float x) {
        float t = Math.clamp((x-a)/(b-a), 0, 1);
        return t*t*(3-2*t);
    }

    private static float slope(float[] h, int n, int p) {
        float dx=0, dz=0;
        for (int z=-1;z<=1;z++) for (int x=-1;x<=1;x++) {
            float v = h[p+z*n+x];
            dx += v*x*(z==0?2:1);
            dz += v*z*(x==0?2:1);
        }
        dx /= 8;
        dz /= 8;
        return (float)Math.sqrt(dx*dx+dz*dz)/METRES;
    }

    private static int ground(float h) { return SEA_LEVEL-1+(int)Math.floor(h/METRES); }

    private record Water(int y, boolean deep, float temp, float depth, int ground) { }

    // Only count /td-find underground_lake witnesses with all neighbours inside the audited chunk.
    private static void pools(Chunk chunk, Water[] wet) {
        int[] offsets={-16,-1,1,16};
        for (int z=1;z<15;z++) for (int x=1;x<15;x++) {
            int i=z*16+x;
            var w=wet[i];
            if (w==null || !w.deep) continue;
            int adjacent=0;
            for (int k:offsets) if (wet[i+k]!=null && wet[i+k].y==w.y) adjacent++;
            if (adjacent>=3) chunk.hit(3,chunk.x*16+x,w.y,chunk.z*16+z,w.temp,w.depth,w.ground,w.y);
        }
    }

    private record Quart(int x, int z, int ground, GeologyModel.Column col, CaveEcology.Habitat[] kinds) {}
    private record View(int score, int x, int y, int z, int floor, int ceiling, int water, int lining) {}

    // Require all eight corners used by Minecraft's fuzzy biome zoom to agree.
    // Prefer large openings, accessible waterlines and exposed matching mineral faces.
    private static void views(Quart[] q, Map<CaveEcology.Habitat,View> out) {
        for (int i=5;i<16;i++) {
            if ((i&3)==0) continue;
            var current=q[i];
            var cols=List.of(q[i-5],q[i-4],q[i-1],current);
            var col=current.col;
            for (int y=FLOOR+12;y<current.ground-MIN_ROOF-4;y+=4) {
                int k=(y-FLOOR)/4;
                var kind=current.kinds[k];
                if (kind==null || col.cavity(y)==0 || col.cavity(y+1)==0) continue;
                boolean same=true;
                int width=0;
                for (var other:cols) {
                    if (k>=other.kinds.length || other.kinds[k]!=kind || other.kinds[k-1]!=kind) {same=false;break;}
                    if (other.col.cavity(y)!=0) width++;
                }
                if (!same) continue;
                int low=y,high=y;
                while (col.cavity(low)!=0) --low;
                while (col.cavity(high)!=0) ++high;
                int mark=col.lining(low)!=0?col.lining(low):col.lining(high);
                int score=width*5+Math.min(12,high-low)+Math.min(high-y,y-low);
                if (mark!=0) score+=10;
                if (kind==CaveEcology.Habitat.AQUIFER && col.cavity(y)==2 && high>col.waterY()+1) score+=24;
                if (out.containsKey(kind) && out.get(kind).score>=score) continue;
                out.put(kind,new View(score,current.x,y,current.z,low,high,col.waterY(),mark));
            }
        }
    }

    private static void survey(long seed, Grid raw, float[][] coarse, Grid site) throws IOException {
        var climate = new BroadEcologyClimate(coarse[0],coarse[2],coarse[3],new float[raw.n*raw.n],
                raw.z,raw.x,raw.n,raw.n,site.z,site.x,site.z+site.n,site.x+site.n,1,256);
        // RangeSurvey stored the erosion inputs with a different lapse correction.
        // Require agreement to catch stride, orientation, or source mistakes.
        int pad = RealisticTerrain.HALO, stride = site.n+2*pad;
        var input = site.path.resolveSibling(site.path.getFileName().toString().replace("-3.f32","-input.f32"));
        float[][] saved = new Grid(input,site.x-pad,site.z-pad,stride).read(3);
        for (int z=0;z<site.n;z++) for (int x=0;x<site.n;x++) {
            var sample=climate.sample(site.x+x,site.z+z);
            int k=(z+pad)*stride+x+pad;
            float temp=sample.temperature()-.006f*(Math.max(0,saved[0][k])-sample.elevation());
            if (!(Math.abs(temp-saved[1][k])<.01f && Math.abs(Math.max(0,sample.precipitation())-saved[2][k])<.1f))
                throw new IOException("Climate mismatch in "+input+" at "+x+","+z);
        }
        var geology = GeologyModel.realistic(seed,FLOOR,1);
        var ecology = Boolean.getBoolean("td.caveSites") ? new CaveEcology(METRES) : null;
        var best = new EnumMap<CaveEcology.Habitat,View>(CaveEcology.Habitat.class);
        float[] heights = site.read(1)[0];
        List<Chunk> chunks = new ArrayList<>();
        // A full one-cell Sobel border and the lowest-column roof used by RealismAudit.scan.
        for (int z0=Math.floorDiv(site.z+16,16)*16;z0+16<site.z+site.n;z0+=16)
            for (int x0=Math.floorDiv(site.x+16,16)*16;x0+16<site.x+site.n;x0+=16) {
                int lowest = Integer.MAX_VALUE;
                for (int z=z0;z<z0+16;z++) for (int x=x0;x<x0+16;x++) {
                    int p = (z-site.z)*site.n+(x-site.x);
                    lowest = Math.min(lowest,ground(heights[p]));
                }
                if (lowest < SEA_LEVEL) continue; // ocean/shore height corrections are not in the survey
                var chunk = new Chunk(x0>>4,z0>>4,lowest-MIN_ROOF-1);
                chunks.add(chunk);
                Water[] wet = new Water[256];
                Quart[] quarts = ecology==null ? null : new Quart[16];
                for (int z=z0;z<z0+16;z++) for (int x=x0;x<x0+16;x++) {
                    int p=(z-site.z)*site.n+(x-site.x);
                    float h=heights[p], slope=slope(heights,site.n,p);
                    int ground=ground(h);
                    var b=climate.sample(x,z);
                    // EcologyClassifier.select, localTemperature, then UndergroundGeneration.climateColumn.
                    float lapse = .006f*(h-Math.max(0,b.elevation()));
                    float temp=b.temperature()-2*(float)Math.tanh(lapse/2);
                    float moisture=Math.clamp(b.precipitation()/(500+20*Math.max(0,b.temperature())),0,2);
                    float drainage=.08f*smooth(30,450,h-b.elevation())+.06f*smooth(.15f,1,slope);
                    float shelter=.06f*smooth(30,400,b.elevation()-h);
                    float rain=Math.clamp(moisture*(1+shelter-drainage),0,2)*(500+20*Math.max(0,temp));
                    float depth=RealisticTerrain.waterTableDepthMeters(seed,x,z,(float)Math.floor(h),slope,temp,rain);
                    var beds = ground>SEA_LEVEL ? new RockColumn(seed,x,z,1,METRES,FLOOR) : null;
                    var col=geology.column(x,z,ground,temp,depth,beds==null?null:beds::host);
                    int water=col.waterY();
                    if (ecology!=null && ((x|z)&3)==0) {
                        var kinds=new CaveEcology.Habitat[(ground-FLOOR)/4+1];
                        for (int k=0;k<kinds.length;k++)
                            kinds[k]=ecology.select(seed,x,4*k+FLOOR,z,1,FLOOR,ground,temp,
                                    Math.clamp(moisture*(1+shelter-drainage),0,2),slope,(short)Math.floor(h));
                        quarts[(z-z0)+(x-x0)/4]=new Quart(x,z,ground,col,kinds);
                    }
                    for (var face:col.caveMarkers()) {
                        if (face.y()<=chunk.top && face.material()>=SALT && face.material()<=GYPSUM)
                            chunk.hit(face.material()-SALT,x,face.y(),z,temp,depth,ground,water);
                    }
                    if (water<=chunk.top && col.cavity(water)==2 && col.cavity(water+1)==1)
                        wet[(z-z0)*16+x-x0]=new Water(water,col.cavity(water-1)==2,temp,depth,ground);
                }
                pools(chunk,wet);
                if (quarts!=null) views(quarts,best);
            }
        System.out.println(site.path.getFileName()+" landChunks="+chunks.size());
        best.forEach((kind,view)->System.out.println(kind+" "+view));
        for (int i=0;i<LABELS.length;i++) {
            int k=i;
            chunks.stream().filter(c->c.counts[k]>0).sorted(Comparator.comparingInt(c->-c.counts[k])).limit(2)
                    .forEach(c->System.out.printf("%s --geology %d %d chunk=%d,%d top=%d counts=%s margin=%s %s%n",
                            LABELS[k],16*c.x+8,16*c.z+8,c.x,c.z,c.top,Arrays.toString(c.counts),
                            Arrays.toString(c.robust),c.examples[k]));
        }
    }

    public static void main(String[] args) throws IOException {
        Locale.setDefault(Locale.ROOT);
        System.out.println("floor="+FLOOR+" counts=[salt faces, sulfur faces, gypsum faces, pool witnesses] "
                +"margin=[salt >37m, sulfur >5 blocks above water, gypsum >25m]");
        long seed = Long.parseLong(args[0]);
        Grid grid = new Grid(args,1);
        float[][] coarse = grid.read(4);
        // RangeSurvey saved signed metres, while BroadEcologyClimate accepts the signed root.
        for (int i=0;i<coarse[0].length;i++) {
            float v=coarse[0][i];
            coarse[0][i]=Math.copySign((float)Math.sqrt(Math.abs(v)),v);
        }
        for (int i=5;i<args.length;i+=4) survey(seed,grid,coarse,new Grid(args,i));
    }
}
