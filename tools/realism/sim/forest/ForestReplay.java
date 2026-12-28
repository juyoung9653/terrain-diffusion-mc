package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Random;

import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.coordinateChance;

/** Reuse the paired forest preview. Each density starts with the same empty space above the soil. */
final class ForestReplay {
    private static final String[] FLOWERS = {"dandelion", "poppy", "oxeye_daisy", "cornflower"};

    public static void main(String[] args) throws IOException {
        try (var out = new PrintStream(new BufferedOutputStream(System.out))) {
            out.println(String.join(" ", EcologyClassifier.BIOMES));
            ForestSimulation.readSites(args[0], (name, site) -> {
                for (var cell : site.cells) out.print(cell.climate().biomeId() + " ");
                out.println();
                for (int i = 1; i < args.length; i++) {
                    site.grow(name, true, Float.parseFloat(args[i]), out);
                    floor(site, out, null, 0, 0, 1, new int[site.n*site.n]);
                    out.println("end");
                }
            });
        }
    }

    // Match ForestLayers.shade, including the double-weighted centre and unmeasured chunk edges.
    private static float shade(ForestSimulation s, int[] canopy, int i) {
        int x = s.x0 + i % s.n, z = s.z0 + i / s.n;
        int shaded = 0, measured = 0;
        for (int tap = 0; tap < 5; tap++) {
            int dx = tap == 1 ? -2 : tap == 2 ? 2 : 0;
            int dz = tap == 3 ? -2 : tap == 4 ? 2 : 0;
            if (((x + dx) >> 4) != (x >> 4) || ((z + dz) >> 4) != (z >> 4)) continue;
            int weight = tap == 0 ? 2 : 1;
            measured += weight;
            if (canopy[i + dx + dz * s.n] >= s.ground[i] + 3) shaded += weight;
        }
        return ForestFloor.shade(shaded, measured, s.cells[i].climate().treeCover(), true);
    }

    // Keep a paired replay independent of loaded neighbours. A new seed instead finishes
    // both passes for a chunk before the next chunk can cast shade or place branches here.
    static void floor(ForestSimulation s, PrintStream out, Layers l, int c, int r, float density, int[] canopy) {
        int n=s.n, area=n*n, span=l==null ? n : 16;
        if (l==null) {
            for (var block : s.blocks.entrySet()) {
                int index = block.getKey() % area;
                canopy[index] = block.getValue().endsWith("_leaves") ? block.getKey()/area : 0;
            }
        } else {
            for (int row=r; row<r+span; row++) for (int col=c; col<c+span; col++) {
                int i=row*n+col;
                canopy[i]=0;
                if (!s.shaded.get(i) && !s.occupied.get(i)) continue;
                // Motion blocking heightmaps ignore vines. A branch also lifts the
                // no-leaves height above the soil, suppressing herbs under that log.
                for (int y=s.ground[i]+36; y>s.ground[i]; y--) {
                    String b=s.blocks.get(y*area+i);
                    if (b==null) continue;
                    if (b.endsWith("_log") || b.equals("mangrove_roots")) {
                        s.occupied.set(i);
                        break;
                    }
                    if (canopy[i]==0 && b.endsWith("_leaves")) canopy[i]=y;
                }
            }
        }
        for (int pass=0; pass<2; pass++)
        for (int row=r; row<r+span; row++) for (int col=c; col<c+span; col++) {
            int i=row*n+col, y=s.ground[i]+1;
            boolean sandy=l!=null && l.sand[i];
            if (s.occupied.get(i) || s.blocks.containsKey(y*area+i)) continue;
            var cell=s.cells[i];
            var climate=cell.climate();
            if (climate.biomeId()<=0) continue;
            int x=s.x0+col, z=s.z0+row;
            String biome=l==null ? "ecology/"+EcologyClassifier.BIOMES.get(climate.biomeId()-1) : l.paths[i];
            if (biome.isEmpty()) continue;
            float slide=l==null ? 0 : l.slide[i];
            boolean layered=!PlantHabitat.isExtreme(biome) && climate.wetness()<.17f && climate.marineInfluence()<.12f;
            GroundcoverKind kind;
            Random rng;
            if (pass==0) {
                if (!s.soil[i] && !sandy) continue;
                rng=new Random(FeatureEcologyMath.decorationSeed(s.seed,x,z,0x47524F554E44434FL));
                if (rng.nextFloat()>=FeatureEcologyMath.groundcoverChance(climate.temperature(),climate.moisture(),
                        climate.treeCover(),climate.slope(),s.seed,x,z,1)) continue;
                kind=FeatureEcologyMath.groundcoverWeights(climate.temperature(),climate.moisture(),
                        climate.treeCover(),climate.slope()).choose(rng.nextFloat());
                if (!PlantHabitat.allows(biome,kind)) continue;
            } else {
                if (l!=null) {
                    if (l.depth[i]>0) {
                        if (l.floodedTree(s,i,density)) continue;
                        if (!PlantHabitat.isExtreme(biome) && canopy[i]==0 && l.bank(s,i,true)>0)
                            s.blocks.put(y*area+i,"lily_pad");
                        continue;
                    }
                    if (!s.soil[i] && !sandy) continue;
                    if (!PlantHabitat.isExtreme(biome)) {
                        int reed=l.bank(s,i,false);
                        if (reed>0) {
                            s.blocks.put(y*area+i,"sugar_cane");
                            if (reed>1) s.blocks.putIfAbsent((y+1)*area+i,"sugar_cane");
                            continue;
                        }
                        if (l.dry[i] && PlantHabitat.allows(biome,GroundcoverKind.MOSS)
                                && l.decorate(s,i,canopy,density)) continue;
                    }
                    if (FeatureEcologyMath.plannedWetlandGroundcoverFactor(y-1,l.nearest(i,n))==0) continue;
                }
                kind=Understory.colony(climate,cell.wet(),cell.height(),s.seed,x,z,true);
                if (!PlantHabitat.allows(biome,kind)) continue;
                if (cell.stand()!=null && !PlantHabitat.isExtreme(biome)) {
                    var replacement=cell.stand().understory(kind,ForestFloor.draw(s.seed,x,z,0x464C4F4F52L));
                    if (PlantHabitat.allows(biome,replacement)) kind=replacement;
                }
                layered &= cell.wet().total()<.05f;
                rng=new Random(FeatureEcologyMath.decorationSeed(s.seed,x,z,0x5354414E44L));
            }
            if (layered) {
                var choice=ForestFloor.colony(kind,climate,shade(s,canopy,i),slide,cell.age(),
                        ForestFloor.draw(s.seed,x,z,0x4C49474854L));
                if (choice==GroundcoverKind.NONE || PlantHabitat.allows(biome,choice)) kind=choice;
            }
            if (sandy && kind!=GroundcoverKind.DEAD_BUSH && kind!=GroundcoverKind.CACTUS) continue;
            String plant = switch (kind) {
                case GRASS -> "short_grass";
                case TALL_GRASS -> "tall_grass";
                case FERN -> "fern";
                case TALL_FERN -> "large_fern";
                case BERRY_BUSH -> "sweet_berry_bush";
                case AZALEA -> "azalea";
                case FLOWER -> FLOWERS[Math.min(3, (int) (4 * FeatureEcologyMath.broadPatch(
                        s.seed ^ 0x424C4F4F4DL, x, z, 14)))];
                case DEAD_BUSH -> "dead_bush";
                case BAMBOO -> "bamboo";
                case MOSS -> "moss_carpet";
                case MUSHROOM -> rng.nextBoolean() ? "brown_mushroom" : "red_mushroom";
                case CACTUS -> sandy && cactusSpace(s, i, y) ? "cactus" : null;
                case NONE -> null;
            };
            if (plant == null) continue;
            int height = switch (kind) {
                case TALL_GRASS, TALL_FERN -> 2;
                case BAMBOO -> 2 + rng.nextInt(3);
                default -> 1;
            };
            while (height > 0 && s.blocks.containsKey((y + height - 1) * area + i)) height--;
            if (height == 1 && (kind == GroundcoverKind.TALL_GRASS || kind == GroundcoverKind.TALL_FERN)) continue;
            for (int h = 0; h < height && !s.blocks.containsKey((y + h) * area + i); h++) {
                s.blocks.put((y+h)*area+i,plant);
                if (out!=null) out.println(i+" "+(y+h)+" "+plant);
            }
        }
    }

    record Layers(boolean[] dry, short[] levels, int stride, int[] depth, float[] speed, boolean[] river,
                  String[] paths, String[] rootPaths, boolean[] sand, float[] slide, boolean[] natural,
                  boolean[] scrub, boolean[] dirtChange, boolean[] coast, boolean[] mangrove, boolean[] swamp,
                  boolean[] soil, short[][] height, float[] recovery) {
        boolean floodedTree(ForestSimulation s, int i, float density) {
            int n=s.n, x=s.x0+i%n, z=s.z0+i/n;
            var site=s.cells[i];
            var c=site.climate();
            if (density==0 || river[i] || speed[i]<0 || !natural[i] || depth[i]>2 || c.temperature()<=0
                    || !CanopyPolicy.wetlandTrees(paths[i]) || !CanopyPolicy.wetlandTrees(rootPaths[i])
                    || !coordinateChance(s.seed,x,z,0x54494445L,32f/256)) return false;
            float chance=CanopyPolicy.baseChance(c,site.wet(),site.height(),s.seed,x,z,1)
                    *Habitat.density(site.age(),c)*recovery[i];
            var rng=new Random(FeatureEcologyMath.decorationSeed(s.seed,x,z,0x524F4F5453L));
            if (rng.nextFloat()>=chance*density) return false;
            var form=CanopyPolicy.wetlandForm(site.wet(),rng.nextFloat());
            if (form==null || form==CanopyPolicy.Form.SWAMP_OAK && !swamp[i]) return false;
            return s.place(i%n,i/n,s.ground[i]-depth[i]+1,form,0,site.age(),rng);
        }

        boolean decorate(ForestSimulation s, int i, int[] canopy, float density) {
            var site=s.cells[i];
            var c=site.climate();
            float wet=site.wet().total(), age=site.age();
            if (wet>=.25f || c.treeCover()<.26f || c.moisture()<.55f || c.temperature()<-5) return false;
            int n=s.n, area=n*n, x=s.x0+i%n, z=s.z0+i/n, y=s.ground[i]+1;
            if (wet<.05f && !coordinateChance(s.seed,x,z,0x524547524F57L,ForestFloor.herbRecovery(slide[i],age)))
                return false;
            float humid=EcologyClassifier.smooth(.7f,1.4f,c.moisture());
            if (coordinateChance(s.seed,x,z,0x4C49414E41L,.23f*EcologyClassifier.smooth(16,25,c.temperature())*humid))
                liana(s,i,canopy[i],FeatureEcologyMath.decorationSeed(s.seed,x,z,0x56494E45L));
            if (density>0 && wet<.05f) {
                float roll=ForestFloor.draw(s.seed,x,z,0x534E414753L);
                if (roll<.062f) {
                    var wood=ForestFloor.wood(c,shade(s,canopy,i),age,slide[i],roll);
                    if (wood!=ForestFloor.Wood.NONE) {
                        int pad=(stride-n)/2;
                        var species=ForestFloor.recruit(c,site.height(),Hillslope.at(height,i%n+pad,i/n+pad,30),
                                age,s.seed,x,z,1);
                        String name=switch (species) {
                            case SPRUCE, SHORT_SPRUCE, PINE, GIANT_SPRUCE -> "spruce";
                            case JUNGLE, OPEN_JUNGLE, GIANT_JUNGLE -> "jungle";
                            case ACACIA -> "acacia";
                            case BIRCH -> "birch";
                            default -> "oak";
                        };
                        if (wood==ForestFloor.Wood.YOUNG && seedling(s,i,y,name)) return true;
                        if (wood==ForestFloor.Wood.SNAG) {
                            int length=2+(int)(3*ForestFloor.draw(s.seed,x,z,0x534E414748L));
                            boolean clear=true;
                            for (int h=1; h<=length; h++) clear &= !s.blocks.containsKey((y+h)*area+i);
                            if (clear) {
                                for (int h=0; h<length; h++) s.blocks.put((y+h)*area+i,name+"_log");
                                return true;
                            }
                        }
                        if (wood==ForestFloor.Wood.NURSE_LOG && fallen(s,i,y,name,true)) return true;
                    }
                }
            }
            if (density>0 && c.slope()<.19f && coordinateChance(s.seed,x,z,0x44454144574FL,
                    .012f*c.treeCover()*(1-age)*(1-age))
                    && fallen(s,i,y,c.temperature()<7 ? "spruce" : c.temperature()>21 ? "jungle" : "oak",false))
                return true;
            if (canopy[i]<y+2) return false;
            float colony=Understory.patch(s.seed^0x434152504554L,x,z);
            if (!coordinateChance(s.seed,x,z,0x5348414445L,colony*humid*(.18f+.68f*age))) return false;
            s.blocks.put(y*area+i,c.temperature()>5 && age<.66f && colony>.70f ? "azalea" : "moss_carpet");
            return true;
        }

        private boolean seedling(ForestSimulation s, int i, int y, String name) {
            int area=s.n*s.n;
            if (!dry[i] || s.ground[i]!=y-1 || s.blocks.containsKey((y+1)*area+i)) return false;
            return s.blocks.putIfAbsent(y*area+i,name+"_sapling")==null;
        }

        private boolean fallen(ForestSimulation s, int i, int y, String name, boolean nurse) {
            int n=s.n, area=n*n, x=i%n, z=i/n;
            long roll=FeatureEcologyMath.decorationSeed(s.seed,s.x0+x,s.z0+z,0x4C4F47L);
            int length=3+Math.floorMod(roll>>>2,3);
            int direction=nurse ? (int)(roll&3) : (roll&3)==0 ? 0 : 3;
            int dx=direction==1 ? -1 : direction==3 ? 1 : 0;
            int dz=direction==2 ? -1 : direction==0 ? 1 : 0;
            if (nurse && ((x+dx*(length-1))>>4!=x>>4 || (z+dz*(length-1))>>4!=z>>4)) {
                dx=-dx;
                dz=-dz;
            }
            for (int k=0; k<length; k++) {
                int j=s.at(x+dx*k,z+dz*k);
                if (j<0 || !dry[j] || s.ground[j]!=y-1 || s.blocks.containsKey(y*area+j)
                        || nurse && !paths[i].equals(paths[j])) return false;
            }
            for (int k=0; k<length; k++) {
                int j=i+k*(dx+n*dz);
                s.blocks.put(y*area+j,name+"_log");
                s.occupied.set(j);
                if (nurse && (k==length/2 || coordinateChance(s.seed,s.x0+j%n,s.z0+j/n,0x4445434159L,.58f)))
                    s.blocks.putIfAbsent((y+1)*area+j,"moss_carpet");
            }
            int sx=x+dx*(length/2)-dz, sz=z+dz*(length/2)+dx;
            if (nurse && sx>>4==x>>4 && sz>>4==z>>4 && paths[i].equals(paths[sz*n+sx]))
                seedling(s,sz*n+sx,y,name);
            return true;
        }

        private void liana(ForestSimulation s, int i, int canopy, long roll) {
            int n=s.n, area=n*n, bottom=s.ground[i]+1;
            for (int y=Math.min(bottom+12,canopy); y>=bottom+3; y--) {
                if (s.blocks.containsKey(y*area+i)) continue;
                for (int j : new int[]{i-1,i+1,i-n,i+n}) {
                    if (j<0 || j>=area || Math.abs(j%n-i%n)>1) continue;
                    String b=s.blocks.get(y*area+j);
                    if (b==null || !b.endsWith("_leaves") && !b.endsWith("_log")) continue;
                    for (int h=0; h<2+Math.floorMod(roll,7) && y-h>bottom; h++)
                        if (s.blocks.putIfAbsent((y-h)*area+i,"vine")!=null) break;
                    return;
                }
            }
        }
        // Match NaturalEcology.PlannedWaterLevels.nearestLevel's Manhattan order and tie breaks.
        int nearest(int i, int n) {
            int pad = (stride-n)/2, x = i%n+pad, z = i/n+pad;
            for (int d = 0; d <= 8; d++) for (int dx = -d; dx <= d; dx++) {
                if (x+dx < 0 || x+dx >= stride) continue;
                int dz = d-Math.abs(dx), at = z*stride+x+dx;
                if (z+dz < stride && levels[at+dz*stride] > 0) return levels[at+dz*stride];
                if (dz != 0 && z-dz >= 0 && levels[at-dz*stride] > 0) return levels[at-dz*stride];
            }
            return 0;
        }

        // Match EcoWetlandGroundcoverFeature where water velocity was supplied.
        int bank(ForestSimulation s, int i, boolean lily) {
            if (speed[i] < 0) return 0;
            var site = s.cells[i];
            var c = site.climate();
            boolean riverOnly = site.wet().total() == 0;
            if (riverOnly && (c.temperature() <= -3 || c.moisture() <= .4f)) return 0;
            var habitat = riverOnly ? new WetlandEcology.Weights(0, 0, 0, .55f) : site.wet();
            if (lily && habitat.mangrove() > .02f) return 0; // Missing coastal affinity.
            int n = s.n, x = s.x0+i%n, z = s.z0+i/n;
            long reedSalt = 0x5745545F52454544L, salt = lily ? 0x5745545F4C494C59L : reedSalt;
            float patch = Understory.patch(s.seed ^ reedSalt, x, z);
            float chance = Understory.bankChance(habitat, c.temperature(), c.slope(), patch, lily);
            if (!coordinateChance(s.seed, x, z, salt, chance)) return 0;
            float shelter = 0;
            for (int offset : lily ? new int[]{0} : new int[]{-1, 1, -n, n}) {
                int j = i+offset;
                if (j < 0 || j >= depth.length || Math.abs(i%n-j%n) > 1 || riverOnly && !river[j]) continue;
                if (s.ground[i] == s.ground[j] && depth[j] > 0)
                    shelter = Math.max(shelter, ForestFloor.bankFactor(depth[j], speed[j], lily));
            }
            if (!coordinateChance(s.seed, x, z, salt, chance*shelter)) return 0;
            return !lily && patch > .5f ? 2 : 1;
        }
    }

    private static boolean cactusSpace(ForestSimulation s, int i, int y) {
        int n = s.n, area = n*n;
        if (i%n == 0 || i%n == n-1 || i < n || i >= area-n || s.blocks.containsKey((y+1)*area+i))
            return false;
        for (int offset : new int[]{-1, 1, -n, n})
            if (s.ground[i+offset] >= y || s.blocks.containsKey(y*area+i+offset)) return false;
        return true;
    }
}
