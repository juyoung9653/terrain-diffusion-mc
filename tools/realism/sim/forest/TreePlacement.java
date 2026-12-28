package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;

import java.util.*;

/** Standalone profile 6, Minecraft 1.21.1. The client supplies the numeric trunk and foliage
 * ranges. Obstacles outside this window, other decorators and live leaf updates are unknown. */
final class TreePlacement implements ForestSimulation.Placement {
    private final ForestReplay.Layers layers;
    private final int[] canopy;

    TreePlacement(ForestReplay.Layers layers) {
        this.layers = layers;
        canopy = new int[layers.depth().length];
    }

    @Override public boolean eligible(int i) {
        return layers.soil()[i] && !layers.paths()[i].isEmpty() && !PlantHabitat.isExtreme(layers.paths()[i]);
    }

    @Override public boolean coastal(int i) { return layers.coast()[i]; }
    @Override public boolean mangrove(int i) { return layers.mangrove()[i]; }

    // EcoTreesFeature checks the two-step bank after earlier stems have been placed.
    // This differs from a giant trunk's plain 2x2 dry-soil requirement.
    @Override public boolean dryBank(ForestSimulation s, int i) {
        var wet=s.cells[i].wet();
        if (wet.freshwaterSwamp()+wet.mangrove()+wet.riparian()<=.1f) return true;
        return (connected(s,i,1,0) || connected(s,i,-1,0))
                && (connected(s,i,0,1) || connected(s,i,0,-1));
    }

    private boolean connected(ForestSimulation s, int i, int dx, int dz) {
        for (int k=0;k<2;k++) {
            int j=s.at(i%s.n+dx,i/s.n+dz);
            if (j<0 || !layers.dry()[j] || !layers.natural()[j] || Math.abs(s.ground[j]-s.ground[i])>1)
                return false;
            String b=s.blocks.get((s.ground[j]+1)*s.n*s.n+j);
            if (b!=null && (b.endsWith("_log") || b.endsWith("_leaves") || b.equals("mangrove_roots")))
                return false;
            i=j;
        }
        return true;
    }

    @Override public void scrub(ForestSimulation s, int i, float missed, float density) {
        if (!layers.scrub()[i] || missed >= density*s.cells[i].stand().scrubChance()*layers.recovery()[i]) return;
        int y=s.ground[i]+1, n=s.n, area=n*n;
        int[] footprint = {i,i-1,i+1,i-n,i+n};
        for (int j : footprint) {
            if (j<0 || j>=area || Math.abs(j%n-i%n)>1 || s.ground[j]>=y
                    || s.ground[j]==y-1 && layers.depth()[j]>0
                    || s.blocks.containsKey(y*area+j) || s.blocks.containsKey((y+1)*area+j)) return;
        }
        s.blocks.put(y*area+i,"acacia_log");
        s.occupied.set(i);
        for (int j : footprint) {
            if (Math.abs(j-i)==1) s.blocks.put(y*area+j,"acacia_leaves");
            s.blocks.put((y+1)*area+j,"acacia_leaves");
            s.shaded.set(j);
        }
    }

    @Override public void decorate(ForestSimulation s, int c, int r, float density) {
        ForestReplay.floor(s, null, layers, c, r, density, canopy);
    }

    @Override public Random random(long seed, int x, int z) {
        // eco_trees follows glow_lichen in the independent biome palette.
        return new PlacementRandom(seed, x, z, 9, 1);
    }

    private static int pick(byte[] dims, int index, Random random) {
        int lo = dims[index], hi = dims[index+1];
        return lo == hi ? lo : lo + random.nextInt(hi-lo+1);
    }

    // Vanilla's replaceable_by_trees tag does not include seedlings, flowering plants,
    // bamboo, shrubs, or moss carpet. Existing logs pass clearance but stay in place.
    private static boolean replaceable(String block) {
        return block == null || block.endsWith("_leaves") || switch (block) {
            case "short_grass", "fern", "dead_bush", "vine", "tall_grass", "large_fern" -> true;
            default -> false;
        };
    }

    @Override public boolean place(ForestSimulation s, int x, int z, int bottom, Form form, int h,
                                   byte[] dims, String species, Random random, String key) {
        boolean pine = form==Form.PINE, spruce = form==Form.SPRUCE, mega = form==Form.GIANT_SPRUCE;
        boolean fancy = form==Form.SPREADING_OAK;
        // TreeFeature draws foliage dimensions before checking the two clearance layers.
        int depth = pine ? pick(dims,5,random) : spruce ? Math.max(4, h-pick(dims,9,random))
                : mega ? pick(dims,11,random) : dims[5];
        int radius = pick(dims,3,random);
        if (pine) radius += random.nextInt(Math.max(1, h-depth+1));
        boolean mangrove=form==Form.MANGROVE;
        if (mangrove) bottom+=1+random.nextInt(3);
        int limit = pine || spruce || mangrove ? 2 : 1;
        int margin = fancy ? 0 : pine || spruce || mangrove || form.giant() || form==Form.ACACIA ? 2 : 1;
        if (bottom+h+1>400) return false;
        for (int dx=-margin; dx<=margin; dx++) for (int dz=-margin; dz<=margin; dz++) {
            int i = s.at(x+dx,z+dz);
            if (i<0) continue;
            int start = Math.max(Math.abs(dx),Math.abs(dz)) <= (form.giant() ? 1 : 0) ? 0 : limit;
            if (s.ground[i]-layers.depth()[i]>=bottom+start) return false;
            boolean noVine=form==Form.SWAMP_OAK || form.giant();
            for (int k=start; k<=h+1; k++) {
                String b=s.blocks.get((bottom+k)*s.n*s.n+i);
                if (b==null || b.endsWith("_log")) continue;
                if (noVine && b.equals("vine")) return false;
                if (!replaceable(b) && !(mangrove && b.startsWith("mangrove_"))) return false;
            }
        }
        if (mangrove) return mangrove(s,x,z,bottom,h,radius,random);
        if (form==Form.ACACIA) {
            acacia(s,x,z,bottom,h,radius,random);
            return true;
        }
        boolean jungle=form==Form.JUNGLE || form==Form.GIANT_JUNGLE;
        var logs=jungle ? new HashSet<Leaf>() : null;
        var leaves=form==Form.SWAMP_OAK || jungle ? new HashSet<Leaf>() : null;
        int width = form.giant() ? 2 : 1;
        int trunk = fancy ? (int)((h+2)*.618)+1 : h;
        for (int dx=0; dx<width; dx++) for (int dz=0; dz<width; dz++) {
            int i = s.at(x+dx,z+dz);
            if (jungle && layers.dirtChange()[i]) logs.add(new Leaf(s.x0+x+dx,bottom-1,s.z0+z+dz));
            s.occupied.set(i);
            for (int y=bottom; y<bottom+trunk-(dx+dz>0 ? 1 : 0); y++) {
                if (jungle) log(s,x+dx,y,z+dz,species,logs);
                else {
                    int pos=y*s.n*s.n+i;
                    if (replaceable(s.blocks.get(pos))) s.blocks.put(pos, species+"_log");
                }
            }
        }
        int offset = pick(dims,7,random);
        if (fancy) {
            broadOak(s,x,z,bottom,h+2,trunk-1,depth,radius,random);
            return true;
        }

        int ring = spruce ? random.nextInt(2) : 0;
        int bound = 1, base = 0;
        if (form==Form.GIANT_JUNGLE)
            giantJungle(s,x,z,bottom,h,radius,depth,random,logs,leaves);
        else
        for (int layer=offset; layer >= (spruce ? -depth : offset-depth); layer--) {
            int y = bottom+h+layer;
            if (mega) {
                int prev = (int)((1-layer)*3.5f/depth);
                ring = (int)(-layer*3.5f/depth);
                if (layer<0 && ring==prev && (y&1)==0 && layer!=-depth) ring++;
            } else if (!pine && !spruce) ring = Math.max(0, radius-1-layer/2);
            for (int dx=-ring; dx<ring+width; dx++) for (int dz=-ring; dz<ring+width; dz++) {
                int u = Math.max(-dx,dx-width+1), v = Math.max(-dz,dz-width+1);
                if (mega) {
                    if (u+v>=7 || u*u+v*v>ring*ring) continue;
                } else if (spruce || pine) {
                    if (ring>0 && u==ring && v==ring) continue;
                } else if (u==ring && v==ring && (random.nextInt(2)==0 || layer==0)) continue;
                if (leaf(s,x+dx,y,z+dz,species) && leaves!=null)
                    leaves.add(new Leaf(s.x0+x+dx,y,s.z0+z+dz));
            }
            if (spruce) {
                if (ring<bound) ring++;
                else {
                    ring=base;
                    base=1;
                    bound=Math.min(bound+1,radius);
                }
            } else if (pine) {
                if (ring>=1 && layer==offset-depth+1) ring--;
                else if (ring<radius) ring++;
            }
        }
        // Decorator draws affect the next candidate. Podzol circles and occasional bees
        // are outside the vegetation overlay.
        if (jungle) jungleDecorators(s,logs,form==Form.JUNGLE,random);
        if (leaves!=null) vines(s,leaves,random,.25f);
        if (mega) for (int k=0; k<20; k++) random.nextInt(64);
        if (key.startsWith("super_birch")) random.nextFloat();
        return true;
    }

    // Horizontal plane iteration, starting at north, is also the random fork direction table.
    private static final int[] DX = {0,1,0,-1}, DZ = {-1,0,1,0};
    private record Tip(int x, int y, int z, int radius) {}

    private static boolean log(ForestSimulation s, int x, int y, int z, String name, Set<Leaf> logs) {
        int i=s.at(x,z);
        if (i>=0) {
            int key=y*s.n*s.n+i;
            String b=s.blocks.get(key);
            if (s.ground[i]>=y || !replaceable(b) && !(name.equals("mangrove")
                    && (b.equals("mangrove_roots") || b.equals("moss_carpet")))) return false;
            s.blocks.put(key,name+"_log");
            s.occupied.set(i);
        }
        if (logs!=null) logs.add(new Leaf(s.x0+x,y,s.z0+z));
        return true;
    }

    private static void acacia(ForestSimulation s, int x, int z, int bottom, int h, int radius, Random random) {
        var tips=new ArrayList<Tip>();
        int direction=random.nextInt(4), bend=h-random.nextInt(4)-1, reach=3-random.nextInt(3);
        int a=x, b=z, top=bottom;
        for (int k=0; k<h; k++) {
            if (k>=bend && k<bend+reach) {
                a+=DX[direction];
                b+=DZ[direction];
            }
            if (log(s,a,bottom+k,b,"acacia",null)) top=bottom+k+1;
        }
        tips.add(new Tip(a,top,b,radius+1));
        int fork=random.nextInt(4);
        if (fork!=direction) {
            a=x; b=z; top=bottom;
            int start=bend-random.nextInt(2)-1, end=Math.min(h,start+1+random.nextInt(3));
            for (int k=Math.max(start,1); k<end; k++) {
                a+=DX[fork];
                b+=DZ[fork];
                if (log(s,a,bottom+k,b,"acacia",null)) top=bottom+k+1;
            }
            if (top>bottom) tips.add(new Tip(a,top,b,radius));
        }
        for (Tip tip:tips) {
            int r=tip.radius;
            for (int dx=-r; dx<=r; dx++) for (int dz=-r; dz<=r; dz++) {
                int u=Math.abs(dx), v=Math.abs(dz);
                if (u<r || v<r) leaf(s,tip.x+dx,tip.y-1,tip.z+dz,"acacia");
                if (u<r && v<r && (u<=1 && v<=1 || u==0 || v==0))
                    leaf(s,tip.x+dx,tip.y,tip.z+dz,"acacia");
            }
        }
    }

    private static void giantJungle(ForestSimulation s, int x, int z, int bottom, int h, int radius, int depth,
                                    Random random, HashSet<Leaf> logs, HashSet<Leaf> leaves) {
        var tips=new ArrayList<Tip>();
        tips.add(new Tip(x,bottom+h,z,radius+1));
        for (int k=h-2-random.nextInt(4); k>h/2; k-=2+random.nextInt(4)) {
            float angle=random.nextFloat()*(float)(Math.PI*2);
            float cos=(float)Math.cos(angle), sin=(float)Math.sin(angle);
            int a=x, b=z;
            for (int d=0; d<5; d++) {
                a=x+(int)(1.5f+cos*d);
                b=z+(int)(1.5f+sin*d);
                log(s,a,bottom+k-3+d/2,b,"jungle",logs);
            }
            tips.add(new Tip(a,bottom+k,b,radius-1));
        }
        for (Tip tip:tips) {
            int extra=tip==tips.getFirst() ? 1 : 0;
            int layers=extra==1 ? depth : 1+random.nextInt(2);
            for (int k=0;k<=layers;k++) {
                int r=tip.radius+k;
                for (int dx=-r;dx<=r+extra;dx++) for (int dz=-r;dz<=r+extra;dz++) {
                    int u=Math.max(-dx,dx-extra), v=Math.max(-dz,dz-extra);
                    if (u+v>=7 || u*u+v*v>r*r) continue;
                    if (leaf(s,tip.x+dx,tip.y-k,tip.z+dz,"jungle"))
                        leaves.add(new Leaf(s.x0+tip.x+dx,tip.y-k,s.z0+tip.z+dz));
                }
            }
        }
    }

    private static void jungleDecorators(ForestSimulation s, HashSet<Leaf> logs, boolean cocoa, Random random) {
        var positions=new ArrayList<>(logs);
        positions.sort(Comparator.comparingInt(Leaf::y));
        if (cocoa && random.nextFloat()<.2f && !positions.isEmpty()) {
            for (Leaf log:positions) {
                if (log.y>positions.getFirst().y+2) break;
                for (int d=0;d<4;d++) {
                    if (random.nextFloat()>.25f) continue;
                    int i=s.at(log.x-s.x0-DX[d],log.z-s.z0-DZ[d]);
                    if (i>=0 && s.ground[i]<log.y && s.blocks.putIfAbsent(log.y*s.n*s.n+i,"cocoa")==null) {
                        random.nextInt(3); // age
                        s.shaded.set(i);
                    }
                }
            }
        }
        for (Leaf log:positions) for (int d:new int[]{3,1,0,2}) {
            if (random.nextInt(3)==0) continue;
            int i=s.at(log.x-s.x0+DX[d],log.z-s.z0+DZ[d]);
            if (i>=0 && s.ground[i]<log.y && s.blocks.putIfAbsent(log.y*s.n*s.n+i,"vine")==null)
                s.shaded.set(i);
        }
    }

    // Profile 6 permits propagules on coastal mud and on shallow still-water beds.
    // Plan every arch before writing anything. Mud below the supplied cap stays in geology.
    private boolean roots(ForestSimulation s, Leaf trunk, Leaf here, int d, List<Leaf> plan, Random rng, int depth) {
        if (depth>=15 || plan.size()>15) return false;
        int span=Math.abs(here.x-trunk.x)+Math.abs(here.z-trunk.z)+trunk.y-here.y;
        boolean fork=span>5 && span<=8 && rng.nextFloat()<.2f;
        boolean across=span<=5 && rng.nextFloat()>=.2f && rng.nextBoolean();
        for (int step=0; step<=(fork ? 1 : 0); step++) {
            int offset=across || step==1 ? 1 : 0;
            Leaf p=new Leaf(here.x+offset*DX[d],here.y-(across ? 0 : 1),here.z+offset*DZ[d]);
            int i=s.at(p.x,p.z);
            if (i<0) return false;
            if (p.y<=s.ground[i]-layers.depth()[i]) continue;
            String b=s.blocks.getOrDefault(p.y*s.n*s.n+i,"");
            if (b.endsWith("_log")) continue;
            plan.add(p);
            if (!roots(s,trunk,p,d,plan,rng,depth+1)) return false;
        }
        return true;
    }

    private boolean mangrove(ForestSimulation s,int x,int z,int y,int h,int radius,Random rng) {
        Leaf base=new Leaf(x,y,z);
        List<Leaf> roots=new ArrayList<>();
        roots.add(new Leaf(x,y-1,z));
        for (int d=0; d<4; d++) {
            Leaf start=new Leaf(x+DX[d],y,z+DZ[d]);
            List<Leaf> arch=new ArrayList<>();
            if (!roots(s,base,start,d,arch,rng,0)) return false;
            roots.addAll(arch);
            roots.add(start);
        }
        int area=s.n*s.n;
        for (Leaf p:roots) {
            int i=s.at(p.x,p.z);
            if (i<0 || p.y<=s.ground[i]-layers.depth()[i]) continue;
            int pos=p.y*area+i;
            if (s.blocks.getOrDefault(pos,"").endsWith("_log")) continue;
            s.blocks.put(pos,"mangrove_roots");
            s.occupied.set(i);
            if (rng.nextFloat()<.5f && p.y>=s.ground[i]) s.blocks.putIfAbsent(pos+area,"moss_carpet");
        }
        List<Leaf> tips=new ArrayList<>();
        for (int k=0; k<h; k++) {
            if (!log(s,x,y+k,z,"mangrove",null) || k==h-1 || rng.nextFloat()>=.5f) continue;
            int dir=rng.nextInt(4);
            // The two configured 0..1 branch-length draws always yield a clamped start of zero.
            rng.nextInt(2);
            rng.nextInt(2);
            int steps=Math.min(h,1+rng.nextInt(4));
            int top=y+k, a=x, b=z;
            for (int j=1;j<steps;j++) {
                a+=DX[dir];
                b+=DZ[dir];
                top=y+k+j;
                tips.add(new Leaf(a,top,b));
                if (log(s,a,top,b,"mangrove",null)) top++;
            }
            if (top>y+k+1) {
                tips.add(new Leaf(a,top,b));
                tips.add(new Leaf(a,top-2,b));
            }
        }
        tips.add(new Leaf(x,y+h,z));
        var leaves=new HashSet<Leaf>();
        for (Leaf p:tips) for (int j=0;j<70;j++) {
            int a=p.x+rng.nextInt(radius)-rng.nextInt(radius);
            int level=p.y+rng.nextInt(2)-rng.nextInt(2);
            int b=p.z+rng.nextInt(radius)-rng.nextInt(radius);
            if (leaf(s,a,level,b,"mangrove")) leaves.add(new Leaf(s.x0+a,level,s.z0+b));
        }
        vines(s,leaves,rng,.125f);
        var positions=new ArrayList<>(leaves);
        positions.sort(Comparator.comparingInt(Leaf::y));
        Collections.shuffle(positions,rng);
        var excluded=new HashSet<Leaf>();
        for (Leaf p:positions) {
            rng.nextInt(1); // only downward attachments
            if (excluded.contains(p) || rng.nextFloat()>=.14f) continue;
            int i=s.at(p.x-s.x0,p.z-s.z0), pos=(p.y-1)*area+i;
            if (i<0 || p.y-2<=s.ground[i] || s.blocks.containsKey(pos) || s.blocks.containsKey(pos-area)) continue;
            for (int a=-1;a<=1;a++) for (int b=-1;b<=1;b++) excluded.add(new Leaf(p.x+a,p.y,p.z+b));
            rng.nextInt(5); // propagule age
            s.blocks.put(pos,"mangrove_propagule");
        }
        rng.nextFloat(); // bee decorator
        return true;
    }

    // TreeDecorator visits the HashSet of world positions in stable ascending height order.
    private record Leaf(int x, int y, int z) {
        @Override public int hashCode() { return (y+z*31)*31+x; }
    }

    private static void vines(ForestSimulation s, HashSet<Leaf> leaves, Random random, float probability) {
        var positions = new ArrayList<>(leaves);
        positions.sort(Comparator.comparingInt(Leaf::y));
        for (var pos : positions) for (int side=0; side<4; side++) {
            if (random.nextFloat()>=probability) continue;
            int x = pos.x-s.x0+(side==0 ? -1 : side==1 ? 1 : 0);
            int z = pos.z-s.z0+(side==2 ? -1 : side==3 ? 1 : 0);
            int i = s.at(x,z);
            if (i<0) continue;
            for (int y=pos.y; y>pos.y-5 && y>s.ground[i]; y--) {
                if (s.blocks.putIfAbsent(y*s.n*s.n+i,"vine")!=null) break;
                // SurfaceWaterDepthFilter rejects any raised non-solid surface, including vines.
                s.shaded.set(i);
            }
        }
    }

    private static boolean leaf(ForestSimulation s, int x, int y, int z, String species) {
        int i = s.at(x,z);
        if (i<0) return true; // Continue the decorator stream across the crop.
        int p = y*s.n*s.n+i;
        if (s.ground[i]>=y || !replaceable(s.blocks.get(p))) return false;
        s.blocks.put(p,species+"_leaves");
        s.shaded.set(i);
        return true;
    }

    // Each level of a spreading oak can add a sloping branch with its own rounded crown.
    private static void broadOak(ForestSimulation s, int x, int z, int bottom, int size, int trunkTop,
                                 int depth, int radius, Random random) {
        oakBranch(s,x,z,bottom+trunkTop,0,0,bottom+size-5,depth,radius);
        for (int k=size-5; k>=.3f*size; k--) {
            double reach = .5*Math.sqrt(k*(size-k))*(random.nextFloat()+.328);
            double angle = random.nextFloat()*2*Math.PI;
            int dx = (int)Math.round(reach*Math.sin(angle)), dz = (int)Math.round(reach*Math.cos(angle));
            int end = bottom+k-1, start = Math.min(bottom+trunkTop,(int)(end-.381*Math.hypot(dx,dz)));
            if (start-bottom>=.2*size) oakBranch(s,x,z,start,dx,dz,end,depth,radius);
        }
    }

    private static void oakBranch(ForestSimulation s, int x, int z, int start, int dx, int dz, int end,
                                  int depth, int radius) {
        int steps = Math.max(Math.abs(end-start),Math.max(Math.abs(dx),Math.abs(dz)));
        // Do not leave a partial limb at a cliff or plant an extra root on adjacent terrain.
        int[] limb = new int[steps+1];
        for (int k=0; k<=steps; k++) {
            float u = steps==0 ? 0 : (float)k/steps;
            int i = s.at(x+Math.round(dx*u),z+Math.round(dz*u));
            int y = start+Math.round((end-start)*u);
            if (i>=0 && s.ground[i]>=y) return;
            limb[k] = i<0 ? -1 : y*s.n*s.n+i;
        }
        for (int p : limb) if (p>=0) {
            if (replaceable(s.blocks.get(p))) s.blocks.put(p,"oak_log");
            s.shaded.set(p%(s.n*s.n));
        }
        for (int k=0; k<=depth; k++) {
            int r = k==0 || k==depth ? radius : radius+1;
            for (int a=-r; a<=r; a++) for (int b=-r; b<=r; b++) {
                double u = Math.abs(a)+.5, v = Math.abs(b)+.5;
                if (u*u+v*v<=r*r) leaf(s,x+dx+a,end+k,z+dz+b,"oak");
            }
        }
    }
}
