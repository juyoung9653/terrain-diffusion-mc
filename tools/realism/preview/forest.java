package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.HabitatClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;

import java.io.*;
import java.util.*;
import java.util.function.BiConsumer;

/** The paired preview keeps independent attempts. Fresh seeds supply a per-chunk tree placer. */
final class ForestSimulation {
    final long seed;
    final int n, x0, z0;
    final int[] ground;
    final boolean[] soil;
    private final boolean[] treeSoil;
    private final boolean[] swampSoil;
    private final short[][] profileHeights;
    private final boolean[] mask;
    private final Map<String, byte[]> dimensions;
    final Site[] cells;
    final Map<Integer,String> blocks;
    final BitSet occupied = new BitSet();
    final BitSet shaded = new BitSet();
    private final Placement placement;

    interface Placement {
        Random random(long seed, int x, int z);
        boolean eligible(int i);
        boolean coastal(int i);
        boolean mangrove(int i);
        boolean dryBank(ForestSimulation s, int i);
        void scrub(ForestSimulation s, int i, float missed, float density);
        void decorate(ForestSimulation s, int c, int r, float density);
        boolean place(ForestSimulation site, int x, int z, int bottom, Form form, int height,
                      byte[] dims, String species, Random random, String key);
    }

    record Site(Sample climate, float height, WetlandEcology.Weights wet, StandClimate stand,
                float age, float before, float after) {}

    public static void main(String[] args) throws IOException {
        readSites(args[0], (name, site) -> {
            if (args.length == 1) site.grow(name, false);
            site.grow(name, true);
        });
    }

    static void readSites(String path, BiConsumer<String, ForestSimulation> consume) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(path)))) {
            long seed = in.readLong();
            int x = in.readInt(), z = in.readInt(), side = in.readInt();
            float[][] field = new float[4][side * side];
            for (var plane : field) for (int i=0; i<plane.length; i++) plane[i] = in.readFloat();
            for (int i=0; i<field[0].length; i++) field[0][i] =
                    Math.copySign((float)Math.sqrt(Math.abs(field[0][i])), field[0][i]);
            var trees = readTrees(in);
            for (String name : List.of("winter", "basin")) {
                var site = new ForestSimulation(seed, in, field, x, z, side, trees);
                consume.accept(name, site);
            }
            if (in.read() != -1) throw new IOException("Unexpected input bytes");
        }
    }

    static Map<String, byte[]> readTrees(DataInputStream in) throws IOException {
        Map<String, byte[]> trees = new HashMap<>();
        for (int count=in.readInt(); count>0; count--) trees.put(in.readUTF(), in.readNBytes(13));
        return trees;
    }

    ForestSimulation(long seed, DataInputStream in, float[][] field, int cx, int cz, int size,
                     Map<String, byte[]> trees) throws IOException {
        this.seed=seed;
        dimensions=trees;
        x0=in.readInt(); z0=in.readInt(); n=in.readInt();
        int pad=in.readInt(), stride=n+2*pad;
        var climate = new BroadEcologyClimate(field[0], field[2], field[3], new float[size*size],
                cz, cx, size, size, z0, x0, z0+n, x0+n, 1, 256);
        float[] metres = new float[stride*stride];
        short[][] height = new short[stride][stride];
        for (int i=0; i<metres.length; i++) metres[i]=height[i/stride][i%stride]=in.readShort();
        Sample[] samples = HabitatClimate.samples(seed, x0-pad, z0-pad, stride, metres, climate, pad, 1, true);
        ground = new int[n*n]; soil = new boolean[n*n]; mask = new boolean[n*n];
        for (int i=0; i<n*n; i++) ground[i]=in.readShort();
        for (int i=0; i<n*n; i++) soil[i]=in.readBoolean();
        for (int i=0; i<n*n; i++) mask[i]=in.readBoolean();
        treeSoil=soil;
        swampSoil=soil;
        profileHeights=null;
        placement=null;
        blocks=new TreeMap<>(); // The paired replay reads the canopy bottom to top.
        cells=stand(height, samples, pad, null);
    }

    /** New terrain already has the profile-6 samples, including its sun and shore corrections. */
    ForestSimulation(long seed, int x0, int z0, int n, Map<String, byte[]> trees, int[] ground,
                     boolean[] soil, boolean[] treeSoil, boolean[] swampSoil,
                     short[][] height, Sample[] samples, float[] recovery, Placement placement) {
        this.seed=seed;
        this.x0=x0; this.z0=z0; this.n=n;
        this.dimensions=trees;
        this.ground=ground; this.soil=soil; this.treeSoil=treeSoil;
        this.swampSoil=swampSoil;
        profileHeights=height;
        this.placement=placement;
        blocks=new HashMap<>();
        mask=new boolean[n*n];
        Arrays.fill(mask,true);
        cells=stand(height, samples, (height.length-n)/2, recovery);
    }

    private boolean canAttempt(int i, Sample s) {
        if (placement!=null) return placement.eligible(i);
        int biome=s.biomeId();
        return soil[i] && biome>0 && biome!=11 && (biome<17 || biome>19);
    }

    private Site[] stand(short[][] height, Sample[] samples, int pad, float[] recovery) {
        int stride=n+2*pad;
        Site[] sites=new Site[n*n];
        for (int i=0; i<n*n; i++) {
            int col=i%n, row=i/n, x=x0+col, z=z0+row, index=(row+pad)*stride+col+pad;
            Sample s=samples[profileHeights==null ? index : i];
            var wet=WetlandEcology.weights(s);
            float h=height[row+pad][col+pad];
            float age=Habitat.maturity(seed,x,z,1);
            StandClimate stand=wet.total()<.05f ? StandClimate.at(s,h,
                    Hillslope.at(height,col+pad,row+pad,30),seed,x,z,1) : null;
            float base=CanopyPolicy.baseChance(s,wet,h,seed,x,z,1)*Habitat.density(age,s)
                    *CanopyPolicy.alpineFactor(s,h,stand!=null);
            if (!canAttempt(i,s)) base=0;
            float before=stand==null ? base : stand.treeChance(base);
            float after=stand==null ? base : CanopyPolicy.shelteredChance(base,before,
                    stand.survival(),stand.winter(),stand.wind(),stand.clearing());
            if (recovery!=null) after*=recovery[i];
            assert 0<=before && before<=1 && 0<=after && after<=1;
            sites[i]=new Site(s,h,wet,stand,age,before,after);
        }
        return sites;
    }

    void grow(String name, boolean corrected) {
        grow(name, corrected, 1, System.out);
    }

    private float chance(Site site, boolean corrected, float density) {
        return Math.min(1f, density * (corrected ? site.after : site.before));
    }

    void grow(String name, boolean corrected, float density, PrintStream out) {
        blocks.clear(); occupied.clear(); shaded.clear();
        double expected=0, ridge=0, temp=0;
        int ridges=0, changed=0, accepted=0, planted=0, trunks=0, canopy=0, exposed=0;
        for (Site site : cells) {
            float chance=chance(site, corrected, density);
            expected+=chance/8; // 32 uniform draws per 256 columns
            temp+=site.climate.temperature();
            if (site.after!=site.before) changed++;
            if (site.stand!=null && site.stand.wind()>=.85f) {
                ridges++;
                ridge+=chance/8;
            }
        }
        // ChunkGenerationTask requests X-major columns, then Z. Real parallel completion
        // depends on the player's route. Keep this order independent of the crop centre.
        for (int a0=0; a0<n; a0+=16) for (int b0=0; b0<n; b0+=16) {
            int c=placement==null ? b0 : a0, r=placement==null ? a0 : b0;
            long chunk=FeatureEcologyMath.decorationSeed(seed,x0+c,z0+r,0x43414e4f5059L);
            var stream=placement==null ? null : placement.random(seed,x0+c,z0+r);
            for (int a=0; a<32; a++) {
                var random=stream!=null ? stream : new Random(FeatureEcologyMath.decorationSeed(chunk,a,0,0x54524545L));
                int x=c+random.nextInt(16), z=r+random.nextInt(16), i=z*n+x;
                var site=cells[i];
                // The sapling filter runs before EcoTreesFeature takes its chance draw.
                if (stream!=null && (!canAttempt(i,site.climate) || shaded.get(i) || occupied.get(i))) continue;
                float missed=random.nextFloat()-chance(site, corrected, density);
                if (missed>=0) {
                    if (stream!=null && site.stand!=null) placement.scrub(this,i,missed,density);
                    continue;
                }
                accepted++;
                var s=site.climate;
                float variant=draw(x,z,0x43524F574EL);
                boolean coastal=profileHeights!=null && FeatureEcologyMath.coastalTropicalCanopy(
                        s.temperature(),s.moisture(),s.slope(),s.marineInfluence());
                if (coastal && !placement.coastal(i)) continue;
                boolean saturated=FeatureEcologyMath.wetlandSedimentCore(site.wet.freshwaterSwamp(),
                        site.wet.mangrove(),s.wetness(),s.slope());
                Form form=stream!=null ? CanopyPolicy.wetlandForm(site.wet,random.nextFloat())
                        : random.nextFloat()<CanopyPolicy.swampOak(site.wet) ? Form.SWAMP_OAK : null;
                if (form==null || form==Form.MANGROVE && !placement.mangrove(i)) {
                    if (stream!=null && saturated) continue;
                    form=CanopyPolicy.dryForm(s,site.wet,site.height,coastal,random.nextFloat(),site.stand!=null);
                }
                if (form==Form.SWAMP_OAK && !swampSoil[i]) continue;
                if (!form.wetland() && (saturated || !treeSoil[i]
                        || placement!=null && !placement.dryBank(this,i))) continue;
                form=Habitat.succession(form,s,site.age,variant);
                if (site.stand!=null) form=site.stand.tree(form,site.age,draw(x,z,0x53504543494553L));
                if (place(x,z,form,variant,site.age,random)) {
                    planted++;
                    if (site.stand!=null && site.stand.wind()>=.85f) exposed++;
                }
            }
            if (placement!=null) placement.decorate(this,c,r,density);
        }
        BitSet covered=new BitSet();
        for (var entry:blocks.entrySet()) {
            int i=entry.getKey()%(n*n);
            if (entry.getValue().endsWith("_leaves") && entry.getKey()/(n*n)>ground[i]) covered.set(i);
        }
        for (int i=0;i<n*n;i++) if (mask[i]) {
            if (covered.get(i)) canopy++;
            if (occupied.get(i)) trunks++;
        }
        out.printf(Locale.ROOT, """
                {"site":"%s","phase":"%s","meanC":%.2f,"expected":%.3f,"ridgeColumns":%d,"ridgeExpected":%.3f,"changedChanceColumns":%d,"accepted":%d,"planted":%d,"ridgePlanted":%d,"maskCanopy":%d,"maskTrunk":%d}
                """,name,corrected?"after":"before",temp/(n*n),expected,ridges,ridge,corrected?changed:0,accepted,planted,exposed,canopy,trunks);
        for (var e : blocks.entrySet())
            out.println((e.getKey()%(n*n))+" "+(e.getKey()/(n*n))+" "+e.getValue());
    }

    private float draw(int x,int z,long salt) {
        return (FeatureEcologyMath.decorationSeed(seed,x+x0,z+z0,salt)>>>40)*0x1.0p-24f;
    }

    int at(int x,int z) {
        return x<0 || z<0 || x>=n || z>=n ? -1 : z*n+x;
    }

    private boolean clear(int x,int z,int bottom,int top) {
        int i=at(x,z);
        if (i<0) return true;
        if (ground[i]>=bottom) return false;
        for (int y=bottom; y<=top; y++) if (blocks.containsKey(y*n*n+i)) return false;
        return true;
    }

    private void leaf(int x,int y,int z,String block) {
        int i=at(x,z);
        if (i<0 || ground[i]>=y) return;
        shaded.set(i);
        int key=y*n*n+i;
        blocks.putIfAbsent(key,block);
    }

    private boolean square(int x,int z,int y) {
        for (int a=0;a<2;a++) for(int b=0;b<2;b++) {
            int i=at(x+a,z+b);
            if (i<0 || !treeSoil[i] || ground[i]!=y) return false;
        }
        return true;
    }

    private static int sample(byte[] dims,int offset,Random random) {
        return random.nextInt(dims[offset],dims[offset+1]+1);
    }

    private boolean place(int x,int z,Form form,float variant,float age,Random rand) {
        return place(x,z,ground[at(x,z)]+1,form,variant,age,rand);
    }

    boolean place(int x,int z,int root,Form form,float variant,float age,Random rand) {
        if (form.giant() && !square(x,z,root-1))
            form=form==Form.GIANT_SPRUCE ? Form.SPRUCE : Form.JUNGLE;
        boolean shortTree=form==Form.SHORT_SPRUCE;
        String key=switch(form) {
            case SHORT_SPRUCE,SPRUCE -> "spruce";
            case PINE -> "pine";
            case GIANT_SPRUCE -> variant<.12f ? "mega_pine" : "mega_spruce";
            case OAK -> "oak";
            case SPREADING_OAK -> "fancy_oak";
            case SWAMP_OAK -> "swamp_oak";
            case BIRCH -> age>.60f && variant<.64f ? "super_birch_bees_0002" : "birch";
            case ACACIA -> "acacia";
            case OPEN_JUNGLE -> placement==null ? "jungle_tree" : "jungle_tree_no_vine";
            case JUNGLE -> "jungle_tree";
            case MANGROVE -> "mangrove";
            case GIANT_JUNGLE -> "mega_jungle_tree";
            default -> throw new IllegalArgumentException("Unexpected coastal species");
        };
        String species=key.contains("pine") || key.contains("spruce") ? "spruce"
                : key.contains("birch") ? "birch" : key.contains("oak") ? "oak"
                : key.contains("jungle") ? "jungle" : key;
        byte[] d=dimensions.get(key);
        int h=shortTree ? CanopyPolicy.shortSpruceHeight(variant) :
                d[0]+rand.nextInt(d[1]+1)+rand.nextInt(d[2]+1);
        if (placement!=null && !shortTree)
            return placement.place(this,x,z,root,form,h,d,species,rand,key);
        int width=form.giant()?2:1;
        CanopyPolicy.Crown crown=CanopyPolicy.Crown.LEGACY;
        if (shortTree) {
            if (profileHeights!=null) {
                int pad=(profileHeights.length-n)/2;
                var slope=Hillslope.at(profileHeights,x+pad,z+pad,30);
                crown=CanopyPolicy.spruceCrown(seed,x+x0,z+z0,1,slope.eastDrop(),slope.southDrop());
            }
            for (int dx=-1;dx<=2;dx++) for (int dz=-1;dz<=1;dz++)
                if (!clear(x+crown.x(dx,dz),z+crown.z(dx,dz),root+(dx==0 && dz==0 ? 0 : 1),root+h+1)) return false;
        } else {
            for (int dx=0;dx<width;dx++) for (int dz=0;dz<width;dz++)
                if (!clear(x+dx,z+dz,root,root+h+1)) return false;
        }
        for (int dx=0;dx<width;dx++) for (int dz=0;dz<width;dz++) {
            int i=at(x+dx,z+dz);
            occupied.set(i);
            for (int y=root;y<root+h;y++) blocks.put(y*n*n+i,species+"_log");
        }
        String leaves=species+"_leaves";
        if (shortTree) {
            for (int y=1;y<=h+1;y++) for (int dx=-1;dx<=2;dx++) for (int dz=-1;dz<=1;dz++)
                if (crown.leaf(dx,dz,h-y)>0) leaf(x+crown.x(dx,dz),root+y,z+crown.z(dx,dz),leaves);
            return true;
        }
        // Vanilla placer ranges drive an approximate envelope. No branch, bee or vine decorators.
        int radius=sample(d,3,rand), layers=sample(d,5,rand), top=root+h+sample(d,7,rand);
        if (form==Form.SPRUCE) layers=h-sample(d,9,rand);
        if (form==Form.GIANT_SPRUCE) { layers=sample(d,11,rand); radius=3; }
        if (form==Form.SPREADING_OAK) { radius++; top=root+h; }
        if (form==Form.ACACIA) layers=2;
        for (int k=0;k<=layers && top-k>root;k++) {
            int ring;
            if (form==Form.PINE) ring=k==layers ? 1 : Math.min(radius+1,k);
            else if (species.equals("spruce")) ring=Math.min(radius,(k+1)/2);
            else ring=k<2 ? Math.max(1,radius-1) : radius;
            for (int dx=-ring;dx<width+ring;dx++) for (int dz=-ring;dz<width+ring;dz++) {
                boolean corner=Math.max(-dx,dx-width+1)==ring && Math.max(-dz,dz-width+1)==ring;
                if (ring>0 && corner && (species.equals("spruce") || k==0 || rand.nextBoolean())) continue;
                leaf(x+dx,top-k,z+dz,leaves);
            }
        }
        return true;
    }
}
