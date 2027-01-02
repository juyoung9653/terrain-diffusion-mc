package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Policy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;
import java.util.function.BiConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/** A fully sampled, bounded plan. Failure rejects the start before any block writes. */
public final class StructureTerrain {
    public record Column(int original, int target, boolean foundation, boolean slopeChecked, boolean levelEdge) {}
    public record Plan(Map<Long, Column> columns) {}
    public record ApplyResult(int changed, int heightSkipped, int materialSkipped, int occupiedSkipped) {}
    private record Pad(PlacementGeometry.Rect rect, int y, StructurePiece source) {}
    private StructureTerrain() {}

    public static boolean shapes(StructureStart start, Policy policy, RegistryAccess access) {
        if (policy.surfaceMode().name().equals("PRESERVE")) return false;
        if (policy.surfaceMode().name().equals("SURFACE")) return true;
        var structure=start.getStructure();
        var step=structure.step();
        var adjustment=structure.terrainAdaptation();
        if (step==GenerationStep.Decoration.SURFACE_STRUCTURES) {
            if (adjustment==TerrainAdjustment.NONE || !StructureSurfaceMetadata.projectsToGround(structure,access))
                return false;
        } else {
            int version=((PolicyStructureStart)(Object)start).terrainDiffusion$policyVersion();
            String id=String.valueOf(access.registryOrThrow(
                    net.minecraft.core.registries.Registries.STRUCTURE).getKey(structure));
            // The four towers have their own height projection. Other steps must
            // prove both a ground anchor and a native foundation, regardless of mod.
            boolean tower=version>=7 && step==GenerationStep.Decoration.FLUID_SPRINGS
                    && StructureSiteCompatibility.towerHeight(id)!=0;
            if (!tower && !(structure.getClass()==JigsawStructure.class
                    && StructureSiteCompatibility.extraGroundStep(version,id,step.name(),adjustment.name())
                    && StructureSurfaceMetadata.projectsToGround(structure,access))) return false;
        }
        return start.getPieces().stream().allMatch(p -> p.getClass()==PoolElementStructurePiece.class);
    }

    public static PlacementGeometry.Rect rect(BoundingBox b) {
        return new PlacementGeometry.Rect(b.minX(), b.minZ(), b.maxX(), b.maxZ());
    }
    public static long key(int x, int z) { return ((long)x << 32) ^ (z & 0xffffffffL); }

    public static Plan plan(StructureStart start, Policy policy, ChunkGenerator generator,
                            RandomState random, LevelHeightAccessor height) {
        return plan(start,policy,generator,random,height,new Long2ObjectOpenHashMap<>());
    }
    public static Plan plan(StructureStart start, Policy policy, ChunkGenerator generator,
                            RandomState random, LevelHeightAccessor height, Map<Long,int[]> sampledHeights) {
        return plan(start,policy,generator,random,height,sampledHeights,(reason,detail) -> {});
    }
    public static Plan plan(StructureStart start, Policy policy, ChunkGenerator generator,
                            RandomState random, LevelHeightAccessor height, Map<Long,int[]> sampledHeights,
                            BiConsumer<String,String> rejected) {
        return plan(start,policy,generator,random,height,sampledHeights,null,rejected);
    }
    /**
     * {@code sampledHeights} remains local to one assembly because its third entry caches
     * policy-dependent material support. {@code sharedHeights} may only memoize raw heights.
     */
    public static Plan plan(StructureStart start, Policy policy, ChunkGenerator generator,
                            RandomState random, LevelHeightAccessor height, Map<Long,int[]> sampledHeights,
                            StructureHeightCache sharedHeights, BiConsumer<String,String> rejected) {
        return plan(start,policy,generator,random,height,sampledHeights,sharedHeights,null,rejected);
    }

    static Plan plan(StructureStart start, Policy policy, ChunkGenerator generator,
                     RandomState random, LevelHeightAccessor height, Map<Long,int[]> sampledHeights,
                     StructureHeightCache sharedHeights, GradeBounds bounds, BiConsumer<String,String> rejected) {
        List<Pad> pads = new ArrayList<>();
        Set<StructurePiece> auditedFoundations=Collections.newSetFromMap(new IdentityHashMap<>());
        int terrainVersion = ((PolicyStructureStart)(Object)start).terrainDiffusion$policyVersion();
        boolean rounded = terrainVersion >= 2;
        List<PlacementGeometry.Rect> paths = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            if (rounded ? !StructurePieceOccupancy.requiresTerrainSupport(piece,terrainVersion>=6)
                    : !StructurePieceOccupancy.hasLegacyTerrainSupport(piece)) continue;
            if (rounded && StructurePieceOccupancy.buriedWellBottom(piece,start.getPieces())) continue;
            if (terrainVersion>=9 && (StructurePieceOccupancy.zenAttachment(piece)
                    || StructurePieceOccupancy.barnAnimal(piece,start.getPieces()))) continue;
            BoundingBox box = piece.getBoundingBox();
            if (piece instanceof PoolElementStructurePiece pool) {
                // Terrain-matching paths follow the terrain; buildings need a rigid foundation.
                if (pool.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) {
                    paths.add(rect(box));
                    continue;
                }
                int grade=terrainVersion>=9 ? StructurePieceOccupancy.groundLevel(pool) : box.minY()+pool.getGroundLevelDelta()-1;
                var mask=rounded ? StructurePieceOccupancy.groundMask(pool,terrainVersion>=7) : null;
                // Only during assembly. Saved positions are already final. Never move a
                // road, a connector, a compound building or a piece touching another box.
                if (terrainVersion>=7 && bounds!=null && bounds.adjust && mask!=null
                        && pool.getJunctions().isEmpty() && pool.getGroundLevelDelta()==1
                        && pool.getPosition().getY()==box.minY() && !StructurePieceOccupancy.road(pool)
                        && bounds.dependency.contains(rect(box)) && bounds.footprint.contains(rect(box))
                        && start.getPieces().stream().noneMatch(p -> p!=pool && rect(box).conflicts(rect(p.getBoundingBox()),2))) {
                    int best=fit(mask,grade,generator,random,height,policy,sampledHeights,sharedHeights);
                    int shift=best-grade;
                    if (shift!=0 && box.minY()+shift>=height.getMinBuildHeight() && box.maxY()+shift<height.getMaxBuildHeight()) {
                        bounds.shifts.put(pool,shift);
                        grade=best;
                    }
                }
                if (mask==null) pads.add(new Pad(rect(box),grade,piece));
                else {
                    auditedFoundations.add(piece);
                    for (var contact:mask) pads.add(new Pad(contact,grade,piece));
                }
            } else pads.add(new Pad(rect(box), box.minY() - 1,piece));
        }
        Map<Long, Column> columns = new HashMap<>();
        // Keep the original HashMap for iteration, diagnostic order and the published plan.
        // Neighbour and duplicate lookups otherwise collide on Long.hashCode(x,z) = x ^ z.
        var index = new Long2ObjectOpenHashMap<Column>();
        int radius = policy.blendRadiusBlocks();
        var blend = terrainVersion >= 5 && radius >= 0 && radius <= 32
                ? new PlacementGeometry.BlendLookup(radius) : null;
        Map<Integer, List<Pad>> rows = new HashMap<>();
        List<PlacementGeometry.Rect> samplingAreas=new ArrayList<>();
        // Policy 5's contour can reach radius+2; retain two untouched validation cells beyond it.
        for (Pad pad:pads) samplingAreas.add(pad.rect.inflate(policy.blendRadiusBlocks()+(terrainVersion>=5 ? 4 : 2)));
        for (var path:paths) samplingAreas.add(path.inflate(2));
        var sampler = terrainVersion >= 5 ? StructureColumnSampler.open(generator, random, height) : null;
        for (var area:samplingAreas) {
            long areaSize = ((long)area.maxX() - area.minX() + 1) * ((long)area.maxZ() - area.minZ() + 1);
            if (areaSize > policy.maxTerrainSamples()) return reject(rejected,"sample budget","single area="+areaSize);
            for (int x = area.minX(); x <= area.maxX(); x++) for (int z = area.minZ(); z <= area.maxZ(); z++) {
                long key = key(x, z);
                if (index.containsKey(key)) continue;
                if (columns.size() >= policy.maxTerrainSamples()) return reject(rejected,"sample budget","combined columns="+columns.size());
                int[] sample=sample(x,z,generator,random,height,sampler,sampledHeights,sharedHeights);
                int original = sample[0];
                int surface = sample[1];
                int nearest = Integer.MAX_VALUE;
                int lower=Integer.MIN_VALUE,upper=Integer.MAX_VALUE;
                Pad lowerPad=null,upperPad=null;
                List<Pad> candidates = pads;
                if (blend != null) {
                    blend.move(x,z);
                    // Exclude only pads the existing axis-aligned cutoff rejects for every Z.
                    if (pads.size() > 8) candidates = rows.computeIfAbsent(x, row -> {
                        List<Pad> matches = new ArrayList<>();
                        for (Pad pad : pads) if (pad.rect.minX() - row <= radius + 2
                                && row - pad.rect.maxX() <= radius + 2) matches.add(pad);
                        return matches;
                    });
                }
                for (Pad candidate : candidates) {
                    int distance = blend != null ? blend.distance(candidate.rect,terrainVersion)
                            : PlacementGeometry.terrainBlendDistance(candidate.rect,x,z,radius,terrainVersion);
                    if (distance == Integer.MAX_VALUE) continue;
                    int min = candidate.y - PlacementGeometry.gradeDrop(distance,terrainVersion);
                    int max = candidate.y + PlacementGeometry.gradeAllowance(distance,terrainVersion);
                    if (min>lower) { lower=min; lowerPad=candidate; }
                    if (max<upper) { upper=max; upperPad=candidate; }
                    nearest=Math.min(nearest,distance);
                }
                if (lower>upper) return reject(rejected,"incompatible foundation levels",x+","+z+" lower="+lower+" upper="+upper
                        +" lowerPad="+describePad(lowerPad)+" upperPad="+describePad(upperPad));
                int target=PlacementGeometry.constrainedHeight(original,lower,upper);
                boolean pathColumn=false;
                for (var path:paths) if (path.distance(x,z)==0) { pathColumn=true; break; }
                if (!PlacementGeometry.boundedEarthwork(original, target, policy.maxCutBlocks(), policy.maxFillBlocks())) {
                    return reject(rejected,target>original ? "fill budget" : "cut budget",x+","+z+" original="+original+" target="+target);
                }
                boolean levelEdge=terrainVersion>=10 && nearest==1;
                boolean slopeChecked=nearest==0 || levelEdge || pathColumn;
                if (slopeChecked || original!=target) {
                    // Fluids in the unchanged outer rim are allowed, but foundations and
                    // terrain-matching village corridors must have dry natural support.
                    if (surface!=original || original<height.getMinBuildHeight()+policy.maxCutBlocks()+2) {
                        return reject(rejected,"water or empty support",x+","+z+" ground="+original+" surface="+surface);
                    }
                    if (sample[2]==0 && sampler!=null && sampler.rules().drySupport(original, surface,
                            policy.maxCutBlocks(), policy.maxFillBlocks())) sample[2]=1;
                    if (sample[2]==0) {
                        var nativeColumn=generator.getBaseColumn(x,z,height,random);
                        boolean safe=true;
                        // Validate all possible bounded adjustments once, then reuse across alternatives.
                        for (int y=original-policy.maxCutBlocks()-1;y<=original;y++) {
                            if (!natural(nativeColumn.getBlock(y))) { safe=false; break; }
                        }
                        for (int y=original+1;safe && y<=original+policy.maxFillBlocks();y++) {
                            if (!nativeColumn.getBlock(y).isAir()) safe=false;
                        }
                        sample[2]=safe?1:-1;
                    }
                    if (sample[2]<0) return reject(rejected,"non-natural support",x+","+z+" original="+original);
                }
                Column column = new Column(original, target, nearest==0, slopeChecked, levelEdge);
                columns.put(key, column);
                index.put(key, column);
            }
        }
        if (terrainVersion >= 5) {
            // Ground masks partition actual contact cells into disjoint rectangles.
            // Do not score whole-box fallbacks: their roof overhangs and air are unaudited.
            Map<StructurePiece,long[]> earthwork=new IdentityHashMap<>();
            for (Pad pad:pads) {
                if (!auditedFoundations.contains(pad.source)) continue;
                long[] counts=earthwork.computeIfAbsent(pad.source,ignored -> new long[2]);
                for (int x=pad.rect.minX();x<=pad.rect.maxX();x++) for (int z=pad.rect.minZ();z<=pad.rect.maxZ();z++) {
                    Column column=index.get(key(x,z));
                    counts[0]++;
                    if (Math.abs((long)column.target-column.original)>=2) counts[1]++;
                }
            }
            for (long[] counts:earthwork.values()) {
                if (!PlacementGeometry.naturalFoundation(counts[0],counts[1],terrainVersion)) {
                    return reject(rejected,"foundation earthwork coverage",
                            "contactColumns="+counts[0]+" deepCutOrFillColumns="+counts[1]);
                }
            }
        }
        return finishPlan(columns,index,bounds,rejected);
    }

    private static int[] sample(int x,int z,ChunkGenerator generator,RandomState random,LevelHeightAccessor height,
                                StructureColumnSampler sampler,Map<Long,int[]> sampledHeights,StructureHeightCache sharedHeights) {
        long key=key(x,z);
        int[] sample=sampledHeights.get(key);
        if (sample==null) {
            StructureHeightCache.Heights raw=sharedHeights==null ? null : sharedHeights.get(key);
            if (raw==null) {
                if (sampler!=null) raw=sampler.heights(x,z);
                if (raw==null) {
                    if (sharedHeights!=null) sharedHeights.recordHeightCall();
                    int oceanFloor=generator.getFirstOccupiedHeight(x,z,Heightmap.Types.OCEAN_FLOOR_WG,height,random);
                    if (sharedHeights!=null) sharedHeights.recordHeightCall();
                    int worldSurface=generator.getFirstOccupiedHeight(x,z,Heightmap.Types.WORLD_SURFACE_WG,height,random);
                    raw=new StructureHeightCache.Heights(oceanFloor,worldSurface);
                }
                if (sharedHeights!=null) sharedHeights.put(key,raw);
            }
            sample=new int[] {raw.oceanFloor(),raw.worldSurface(),0};
            sampledHeights.put(key,sample);
        }
        return sample;
    }

    private static int fit(List<PlacementGeometry.Rect> mask,int grade,ChunkGenerator generator,RandomState random,
                           LevelHeightAccessor height,Policy policy,Map<Long,int[]> samples,StructureHeightCache shared) {
        int count=0;
        for (var rect:mask) count+=(rect.maxX()-rect.minX()+1)*(rect.maxZ()-rect.minZ()+1);
        if (count<4 || count>policy.maxTerrainSamples()) return grade;
        var sampler=StructureColumnSampler.open(generator,random,height);
        int[] values=new int[count];
        int i=0;
        for (var rect:mask) for (int x=rect.minX();x<=rect.maxX();x++) for (int z=rect.minZ();z<=rect.maxZ();z++) {
            int[] sample=sample(x,z,generator,random,height,sampler,samples,shared);
            if (sample[0]!=sample[1]) return grade;
            values[i++]=sample[0];
        }
        return ComponentGeometry.bestGrade(grade,values,policy.maxCutBlocks(),policy.maxFillBlocks());
    }

    // Assembly only. Remember the envelope, not the columns, and defer rejection until all
    // slope checks pass so the first failure and its diagnostic stay in the original order.
    static final class GradeBounds {
        final Map<PoolElementStructurePiece,Integer> shifts=new IdentityHashMap<>();
        boolean adjust=true;
        private final PlacementGeometry.Rect footprint, dependency;
        private int minX=Integer.MAX_VALUE, minZ=Integer.MAX_VALUE, maxX=Integer.MIN_VALUE, maxZ=Integer.MIN_VALUE;
        private boolean fits=true;

        GradeBounds(PlacementGeometry.Rect footprint, PlacementGeometry.Rect dependency) {
            this.footprint=footprint;
            this.dependency=dependency;
        }

        private void include(int x,int z,boolean changed) {
            if (changed && (x<footprint.minX() || x>footprint.maxX() || z<footprint.minZ() || z>footprint.maxZ())) fits=false;
            minX=Math.min(minX,x);
            minZ=Math.min(minZ,z);
            maxX=Math.max(maxX,x);
            maxZ=Math.max(maxZ,z);
        }

        boolean fits() {
            return fits && minX>=dependency.minX() && minZ>=dependency.minZ()
                    && maxX<=dependency.maxX() && maxZ<=dependency.maxZ();
        }

        PlacementGeometry.Rect envelope() {
            return minX>maxX ? null : new PlacementGeometry.Rect(minX,minZ,maxX,maxZ);
        }
    }

    static Plan finishPlan(Map<Long,Column> columns, Long2ObjectOpenHashMap<Column> index,
                           GradeBounds bounds, BiConsumer<String,String> rejected) {
        // The same twelve neighbours determine protectsGrade. Collect both endpoints
        // here instead of walking the published plan again for admission and influence.
        for (var entry : columns.entrySet()) {
            int x = (int)(entry.getKey() >> 32), z = (int)(long)entry.getKey();
            Column current=entry.getValue();
            boolean changed=current.original!=current.target;
            boolean constrained=current.slopeChecked || changed;
            boolean protect=constrained;
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
                int distance = Math.abs(dx) + Math.abs(dz);
                if (distance == 0 || distance > 2) continue;
                Column other = index.get(key(x + dx, z + dz));
                if (other==null || !(constrained || other.slopeChecked || other.original!=other.target)) continue;
                protect=true;
                if (!PlacementGeometry.slope(current.target, other.target, distance)) {
                    return reject(rejected,"slope",x+","+z+" target="+current.target+" neighbor="+other.target+" distance="+distance);
                }
            }
            if (protect && bounds!=null) bounds.include(x,z,changed);
        }
        // Packed X/Z keys share many Long hashes. Map.copyOf uses linear-probing MapN,
        // making neighborhood lookups quadratic on a grid; HashMap treeifies those bins.
        return new Plan(Collections.unmodifiableMap(new HashMap<>(columns)));
    }
    /** Every endpoint participating in the accepted local grade constraints. */
    public static boolean protectsGrade(Plan plan,int x,int z) {
        Column column=plan.columns().get(key(x,z));
        if (column==null) return false;
        if (column.slopeChecked() || column.original()!=column.target()) return true;
        for (int dx=-2;dx<=2;dx++) for (int dz=-2;dz<=2;dz++) {
            int distance=Math.abs(dx)+Math.abs(dz);
            if (distance==0 || distance>2) continue;
            Column neighbor=plan.columns().get(key(x+dx,z+dz));
            if (neighbor!=null && (neighbor.slopeChecked() || neighbor.original()!=neighbor.target())) return true;
        }
        return false;
    }

    private static String describePad(Pad pad) {
        if (pad==null) return "none";
        return (pad.source instanceof PoolElementStructurePiece pool ? pool.getElement() : pad.source.getClass().getName())
                +" y="+pad.y+" rect="+pad.rect;
    }

    private static Plan reject(BiConsumer<String,String> rejected,String reason,String detail) {
        rejected.accept(reason,detail);
        return null;
    }

    static boolean natural(BlockState state) {
        return state.getFluidState().isEmpty() && !state.hasBlockEntity()
                && (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD)
                    || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL)
                    || state.is(Blocks.SNOW_BLOCK));
    }

    public static ApplyResult apply(Plan plan, ChunkAccess chunk, Policy policy) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int changed=0, heightSkipped=0, materialSkipped=0, occupiedSkipped=0;
        int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
        for (int x = minX; x < minX + 16; x++) for (int z = minZ; z < minZ + 16; z++) {
            Column column = plan.columns.get(key(x, z));
            if (column == null || (column.target == column.original && !column.foundation && !column.levelEdge)) continue;
            int actual = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
            if (!PlacementGeometry.boundedEarthwork(actual, column.target, policy.maxCutBlocks(), policy.maxFillBlocks())) {
                heightSkipped++; continue;
            }
            BlockState top = chunk.getBlockState(cursor.set(x, actual, z));
            if (!natural(top)) { materialSkipped++; continue; }
            BlockState under = chunk.getBlockState(cursor.set(x, actual - 1, z));
            if (!natural(under)) { materialSkipped++; continue; }
            boolean safe = true;
            for (int y = Math.min(actual, column.target); y <= Math.max(actual, column.target); y++) {
                BlockState state = chunk.getBlockState(cursor.set(x, y, z));
                if (!(state.isAir() || natural(state))) { safe = false; break; }
            }
            if (!safe) { occupiedSkipped++; continue; }
            if (actual==column.target) continue;
            if (column.target < actual) {
                for (int y = actual; y > column.target; y--) chunk.setBlockState(cursor.set(x, y, z), Blocks.AIR.defaultBlockState(), false);
            } else {
                for (int y = actual; y < column.target; y++) chunk.setBlockState(cursor.set(x, y, z), under, false);
            }
            chunk.setBlockState(cursor.set(x, column.target, z), top, false);
            changed++;
        }
        return new ApplyResult(changed,heightSkipped,materialSkipped,occupiedSkipped);
    }
}
