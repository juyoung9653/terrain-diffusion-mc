package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.mixin.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.pools.*;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import java.util.*;

/** Entity/jigsaw marker templates are components, but are not buildings or foundations. */
public final class StructurePieceOccupancy {
    public record SoilFloor(int x,int z,Set<net.minecraft.world.level.block.state.BlockState> states) {}
    private record Templates(ComponentGeometry.Footprint legacy,ComponentGeometry.Footprint single,
                             Map<Integer,Optional<List<PlacementGeometry.Rect>>> groundMasks,
                             List<SoilFloor> soilFloor, GroundLayout layout) {}
    record GroundLayout(int width, BitSet exterior, List<PlacementGeometry.Rect> pads) {
        boolean outside(BlockPos pos) {
            return pos.getX()>=0 && pos.getX()<width && pos.getZ()>=0 && exterior.get(pos.getZ()*width+pos.getX());
        }
    }
    private static final Map<StructureTemplate,Templates> CACHE=Collections.synchronizedMap(new WeakHashMap<>());
    private enum Version { LEGACY_342, AREA_411, UNKNOWN }
    private static final Map<Class<?>,Version> AUDITED=new java.util.concurrent.ConcurrentHashMap<>();
    private enum GeometryRule { MOSS, CALCITE, UNKNOWN }
    private static final Map<net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList,GeometryRule>
            PROCESSORS=Collections.synchronizedMap(new IdentityHashMap<>());
    private static final String VERSIONED="com.finndog.moogs_structures.world.structures.pieces.VersionAwareSinglePoolElement";
    // Moog's Structure Lib 3.4.2 resolves the inherited template once; its extra processor changes entities only.
    private static final Map<String,String> VERSIONED_BYTES=Map.of(
            "com/finndog/moogs_structures/world/structures/pieces/VersionAwareSinglePoolElement.class","d0d4fda99e1dede2996587300edca03849d66be6bdb2ff1667cf1575b4c4cca3",
            "com/finndog/moogs_structures/world/processors/HangingEntityAnchorProcessor.class","2b84dcdd9152371ac6a1d8e0bb9929c6f028ac6006b0c196a52d046fbdb3ee97",
            "com/finndog/moogs_structures/world/processors/StructureEntityProcessor.class","7090d063c537ac20c013f19664155f3c7f5266e0a15bdd9a0e4dc4a3cfdd4cd8");
    private static final Map<String,String> VERSIONED_411_BYTES=Map.of(
            "com/finndog/moogs_structures/world/structures/pieces/VersionAwareSinglePoolElement.class","5f95921b2bad1899d05e5387aeb2fc6002da62b05a8f9d9f9361e822ed2f1663",
            "com/finndog/moogs_structures/world/processors/HangingEntityAnchorProcessor.class","cbae017bc2b4c0b6e7cd7130eb2c795170daf918bfe2b5916b30e3df640413b6",
            "com/finndog/moogs_structures/world/processors/StructureEntityProcessor.class","7090d063c537ac20c013f19664155f3c7f5266e0a15bdd9a0e4dc4a3cfdd4cd8");
    private StructurePieceOccupancy() {}
    public static void clear() { CACHE.clear(); AUDITED.clear(); PROCESSORS.clear(); }
    public static boolean hasBlocks(StructurePiece piece) {
        if (!(piece instanceof PoolElementStructurePiece pool)) return true;
        return hasBlocks(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates(),false);
    }
    /** Paths still enter grade validation; features and AIR-only entity markers never request a pad. */
    public static boolean requiresTerrainSupport(StructurePiece piece) {
        if (!(piece instanceof PoolElementStructurePiece pool)) return true;
        return hasBlocks(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates(),true);
    }
    /** Keep the original support rule when rebuilding a start saved before marker recognition. */
    public static boolean requiresTerrainSupport(StructurePiece piece, boolean recognizeMarkers) {
        if (recognizeMarkers && piece.getClass()==PoolElementStructurePiece.class
                && airMarker((PoolElementStructurePiece)piece)!=null) return false;
        return requiresTerrainSupport(piece);
    }
    static boolean zenAttachment(StructurePiece piece) {
        return piece instanceof PoolElementStructurePiece pool && pool.getElement().getClass()==SinglePoolElement.class
                && ((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$templateIdentity().left()
                        .map(id -> id.getNamespace().startsWith("zens_better_") && ComponentGeometry.zenAttachment(id.toString()))
                        .orElse(false);
    }
    private static String templateId(StructurePiece piece) {
        if (!(piece instanceof PoolElementStructurePiece pool) || !(pool.getElement() instanceof SinglePoolElement)) return "";
        return ((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$templateIdentity().left()
                .map(Object::toString).orElse("");
    }

    // Some rigid buildings have a built-in basement below the socket that meets the street.
    static int groundLevel(PoolElementStructurePiece pool) {
        int nativeLevel=pool.getBoundingBox().minY()+pool.getGroundLevelDelta()-1;
        if (pool.getElement().getClass()!=SinglePoolElement.class) return nativeLevel;
        String id=templateId(pool);
        if (!(id.startsWith("zens_better_villages:") && id.contains("/houses/"))
                && !id.startsWith("zens_better_pillager_outposts:")
                && !id.startsWith("zens_better_woodland_mansions:")) return nativeLevel;
        var template=((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$template(
                ((PoolElementPieceAccess)pool).terrainDiffusion$templates());
        var palettes=((StructureTemplatePaletteAccess)template).terrainDiffusion$palettes();
        if (palettes.size()!=1) return nativeLevel;
        for (var block:palettes.getFirst().blocks()) {
            if (block.nbt()==null || !block.nbt().getString("pool").equals("minecraft:empty")) continue;
            switch (block.nbt().getString("name")) {
                case "minecraft:building_entrance","zens_better_pillager_outposts:keep",
                     "zens_better_pillager_outposts:building","zens_better_pillager_outposts:gate_entry",
                     "zens_better_pillager_outposts:tower_entry","zens_better_woodland_mansions:wing_door",
                     "zens_better_woodland_mansions:corner_door":
                    return pool.getPosition().getY()+block.pos().getY()-1;
            }
        }
        return nativeLevel;
    }

    static boolean barnAnimal(StructurePiece child,List<StructurePiece> pieces) {
        if (!ComponentGeometry.animalMarker(templateId(child))) return false;
        return pieces.stream().anyMatch(parent -> containedMob(parent,child));
    }
    private static boolean containedMob(StructurePiece parent,StructurePiece child) {
        var box=child.getBoundingBox();
        if (box.getXSpan()!=1 || box.getZSpan()!=1 || box.getYSpan()>3
                || !parent.getBoundingBox().isInside(box.getCenter())
                || box.minY()<=parent.getBoundingBox().minY() || box.maxY()>=parent.getBoundingBox().maxY()) return false;
        String marker=templateId(child);
        if (marker.startsWith("zens_better_woodland_mansions:compat/"))
            return templateId(parent).startsWith("zens_better_woodland_mansions:");
        if (!ComponentGeometry.animalMarker(marker)) return false;
        return ComponentGeometry.livestockHouse(templateId(parent));
    }
    /**
     * One immutable world-space write mask for a known rigid single-pool
     * element. Unknown elements and spatial processors return {@code null} so
     * callers retain their conservative envelope.
     */
    public static Set<Long> templateWritePositions(StructurePiece piece) {
        if (piece.getClass()!=PoolElementStructurePiece.class) return null;
        var pool=(PoolElementStructurePiece)piece;
        if (pool.getElement().getClass()!=SinglePoolElement.class
                || pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID
                || !ruleOnly(pool)) return null;
        var template=((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$template(
                ((PoolElementPieceAccess)pool).terrainDiffusion$templates());
        var positions=new HashSet<Long>();
        for (var palette:((StructureTemplatePaletteAccess)template).terrainDiffusion$palettes())
            for (var block:palette.blocks()) if (ComponentGeometry.write(BuiltInRegistries.BLOCK
                    .getKey(block.state().getBlock()).toString(),
                    block.nbt()==null ? null : block.nbt().getString("final_state"),false)
                    != ComponentGeometry.Write.NONE) {
                var local=block.pos();
                int x, z;
                switch (pool.getRotation()) {
                    case NONE -> { x=local.getX(); z=local.getZ(); }
                    case CLOCKWISE_90 -> { x=-local.getZ(); z=local.getX(); }
                    case CLOCKWISE_180 -> { x=-local.getX(); z=-local.getZ(); }
                    case COUNTERCLOCKWISE_90 -> { x=local.getZ(); z=-local.getX(); }
                    default -> { return null; }
                }
                positions.add(BlockPos.asLong(pool.getPosition().getX()+x,
                        pool.getPosition().getY()+local.getY(),pool.getPosition().getZ()+z));
            }
        return Set.copyOf(positions);
    }
    private static boolean ruleOnly(PoolElementStructurePiece pool) {
        for (var processor:((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$processors()
                .value().list()) if (processor.getClass()!=net.minecraft.world.level.levelgen.structure
                .templatesystem.RuleProcessor.class) return false;
        return true;
    }
    /** Exact, unprocessed bottom-layer soil only; never infer a floor from a roof or a road. */
    public static List<SoilFloor> soilFloor(PoolElementStructurePiece pool) {
        if (pool.getClass()!=PoolElementStructurePiece.class
                || pool.getElement().getClass()!=SinglePoolElement.class
                || pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID
                || pool.getGroundLevelDelta()!=1 || pool.getPosition().getY()!=pool.getBoundingBox().minY()
                || !((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$processors().value().list().isEmpty())
            return List.of();
        var data=templateData(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates());
        return data==null ? List.of() : data.soilFloor();
    }

    private static boolean soil(net.minecraft.world.level.block.state.BlockState state) {
        return state.getFluidState().isEmpty() && !state.hasBlockEntity()
                && (state.is(net.minecraft.tags.BlockTags.DIRT)
                    || state.is(net.minecraft.world.level.block.Blocks.SAND)
                    || state.is(net.minecraft.world.level.block.Blocks.RED_SAND)
                    || state.is(net.minecraft.world.level.block.Blocks.GRAVEL));
    }
    public static boolean buriedWellBottom(StructurePiece piece,List<StructurePiece> pieces) {
        boolean buried=coveredShaft(piece,pieces);
        if (buried) StructurePlacementRuntime.count("component geometry","buried well surface pad omitted");
        return buried;
    }
    private static boolean coveredShaft(StructurePiece piece,List<StructurePiece> pieces) {
        if(piece.getClass()!=PoolElementStructurePiece.class) return false;
        var pool=(PoolElementStructurePiece)piece;
        if(pool.getElement().getClass()!=LegacySinglePoolElement.class
                || pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID) return false;
        var access=(SinglePoolTemplateAccess)pool.getElement();
        String id=access.terrainDiffusion$templateIdentity().left().map(Object::toString).orElse("");
        if(!id.equals("minecraft:village/common/well_bottom")
                && !id.equals("terrain-diffusion-mc:basic_village/common/well_bottom")) return false;
        if(templateData(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates())==null) return false;
        var box=piece.getBoundingBox();
        for(var parent:pieces) {
            if(parent==piece || parent.getClass()!=PoolElementStructurePiece.class) continue;
            var element=((PoolElementStructurePiece)parent).getElement();
            if(element.getClass()!=LegacySinglePoolElement.class
                    || element.getProjection()!=StructureTemplatePool.Projection.RIGID) continue;
            String parentId=((SinglePoolTemplateAccess)element).terrainDiffusion$templateIdentity().left()
                    .map(Object::toString).orElse("");
            if(!parentId.startsWith("minecraft:village/") && !parentId.startsWith("terrain-diffusion-mc:basic_village/")) continue;
            if(ComponentGeometry.buriedWell(id,StructureTerrain.rect(box),box.minY(),box.maxY(),
                    StructureTerrain.rect(parent.getBoundingBox()),parent.getBoundingBox().minY())) {
                return true;
            }
        }
        return false;
    }
    // Only a known single template, at its actual ground plane. BlockIgnore(STRUCTURE_BLOCK)
    // cannot transform or move any other block. Other processors keep the previous rules.
    static boolean road(PoolElementStructurePiece pool) {
        if (!(pool.getElement() instanceof SinglePoolElement)) return true;
        return ((SinglePoolTemplateAccess)pool.getElement()).terrainDiffusion$templateIdentity().left()
                .map(id -> TemplateGroundRules.road(id.getPath())).orElse(true);
    }
    static GroundLayout layout(PoolElementStructurePiece pool) {
        if (pool.getClass()!=PoolElementStructurePiece.class || pool.getGroundLevelDelta()!=1
                || pool.getPosition().getY()!=pool.getBoundingBox().minY()
                || pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID
                || (pool.getElement().getClass()!=SinglePoolElement.class
                && pool.getElement().getClass()!=LegacySinglePoolElement.class)) return null;
        var single=(SinglePoolTemplateAccess)pool.getElement();
        var id=single.terrainDiffusion$templateIdentity().left().orElse(null);
        if (id==null || TemplateGroundRules.road(id.getPath()) || ChapelTerrainProcessor.handles(id)) return null;
        for (var processor:single.terrainDiffusion$processors().value().list()) {
            if (processor.getClass()!=net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor.class)
                return null;
            var encoded=net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType.SINGLE_CODEC
                    .encodeStart(com.mojang.serialization.JsonOps.INSTANCE,processor).result().orElse(null);
            if (encoded==null || !encoded.isJsonObject()) return null;
            var blocks=encoded.getAsJsonObject().get("blocks");
            if (blocks==null || !blocks.isJsonArray() || blocks.getAsJsonArray().size()!=1
                    || !blocks.getAsJsonArray().get(0).isJsonObject()
                    || !new com.google.gson.JsonPrimitive("minecraft:structure_block").equals(
                    blocks.getAsJsonArray().get(0).getAsJsonObject().get("Name"))) return null;
        }
        var manager=((PoolElementPieceAccess)pool).terrainDiffusion$templates();
        return inspectTemplate(single.terrainDiffusion$template(manager)).layout();
    }

    /** Policy-two contact footprint. Null requests the original conservative whole-box pad. */
    public static List<PlacementGeometry.Rect> groundMask(PoolElementStructurePiece pool) {
        return groundMask(pool,false);
    }
    static List<PlacementGeometry.Rect> groundMask(PoolElementStructurePiece pool,boolean separate) {
        var layout=separate ? layout(pool) : null;
        if (layout!=null) return transform(pool,layout.pads());
        if (pool.getClass()!=PoolElementStructurePiece.class
                || pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID) return null;
        int band=pool.getGroundLevelDelta();
        if (band<0 || band>16) return null;
        var data=templateData(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates(),separate);
        if (data==null) return null;
        List<PlacementGeometry.Rect> local;
        synchronized (data.groundMasks()) {
            local=data.groundMasks().computeIfAbsent(band,key -> Optional.ofNullable(
                    ComponentGeometry.groundMask(data.legacy().solid(),key))).orElse(null);
        }
        if (local==null) return null;
        return transform(pool,local);
    }
    private static List<PlacementGeometry.Rect> transform(PoolElementStructurePiece pool,List<PlacementGeometry.Rect> local) {
        int rotation=switch(pool.getRotation()) { case NONE -> 0; case CLOCKWISE_90 -> 1; case CLOCKWISE_180 -> 2; case COUNTERCLOCKWISE_90 -> 3; };
        return local.stream().map(rect -> ComponentGeometry.transform(rect,rotation,pool.getPosition().getX(),pool.getPosition().getZ())).toList();
    }
    /** Reproduce policy-one support exactly when rebuilding a previously accepted start's plan. */
    public static boolean hasLegacyTerrainSupport(StructurePiece piece) {
        if (!(piece instanceof PoolElementStructurePiece pool)) return true;
        return legacySupport(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates());
    }
    private static boolean legacySupport(StructurePoolElement element,StructureTemplateManager manager) {
        if (element==EmptyPoolElement.INSTANCE) return false;
        if (element.getClass()==ListPoolElement.class) {
            for (var child:((ListPoolElementsAccess)element).terrainDiffusion$elements()) if (legacySupport(child,manager)) return true;
            return false;
        }
        if (element.getClass()!=LegacySinglePoolElement.class) return true;
        // Saved policy-one plans used whole boxes for every processed template.
        if (!((SinglePoolTemplateAccess)element).terrainDiffusion$processors().value().list().isEmpty()) return true;
        var footprint=template(element,manager);
        return footprint==null || footprint.needsSupport();
    }
    /** Scoped to one generated start's pair scan, before terrain planning can move its pieces. */
    public static final class CollisionContext {
        public static boolean stacked(StructurePiece first,StructurePiece second) {
            var box=second.getBoundingBox();
            return first instanceof PoolElementStructurePiece a && second instanceof PoolElementStructurePiece b
                    && a.getElement().getProjection()==StructureTemplatePool.Projection.RIGID
                    && b.getElement().getProjection()==StructureTemplatePool.Projection.RIGID
                    && a.getBoundingBox().intersects(box.minX(),box.minZ(),box.maxX(),box.maxZ());
        }
        private final Map<StructurePiece,Boolean> writes=new IdentityHashMap<>();
        private final ComponentGeometry.FootprintCache<StructurePiece> footprints=
                new ComponentGeometry.FootprintCache<>(StructurePieceOccupancy::occupied);
        public boolean hasBlocks(StructurePiece piece) {
            return writes.computeIfAbsent(piece,StructurePieceOccupancy::hasBlocks);
        }
        /** Native terrain-matching paths deliberately share attachment envelopes with buildings. */
        public boolean conflicts(StructurePiece first,StructurePiece second,boolean envelopesConflict) {
            if (!envelopesConflict) return false;
            if (containedMob(first,second) || containedMob(second,first)) return false;
            if (!first.getBoundingBox().intersects(second.getBoundingBox())
                    && (zenAttachment(first) || zenAttachment(second))) return false;
            if (nativePath(first) || nativePath(second) || nativeFeature(first) || nativeFeature(second)) return false;
            var a=footprints.get(first);
            var b=footprints.get(second);
            // Zombie village rules can change states but cannot move the parent down into its shaft.
            if (a==null || b==null) {
                if (a==null && b==null) return true;
                var parent=a==null ? first : second;
                var shaft=a==null ? second : first;
                if (!coveredShaft(shaft,List.of(parent))) return true;
                var town=(PoolElementStructurePiece)parent;
                var well=(PoolElementStructurePiece)shaft;
                return !ruleOnly(town) || town.getPosition().getY()!=town.getBoundingBox().minY()
                        || well.getPosition().getY()!=well.getBoundingBox().minY();
            }
            return a.conflicts(b);
        }
    }
    private static boolean nativeFeature(StructurePiece piece) {
        return piece.getClass()==PoolElementStructurePiece.class
                && ((PoolElementStructurePiece)piece).getElement().getClass()==FeaturePoolElement.class;
    }
    private static boolean nativePath(StructurePiece piece) {
        if (piece.getClass()!=PoolElementStructurePiece.class) return false;
        var element=((PoolElementStructurePiece)piece).getElement();
        if ((element.getClass()!=LegacySinglePoolElement.class && element.getClass()!=SinglePoolElement.class)
                || element.getProjection()!=StructureTemplatePool.Projection.TERRAIN_MATCHING) return false;
        var access=(SinglePoolTemplateAccess)element;
        if (!access.terrainDiffusion$templateIdentity().left().map(id -> ComponentGeometry.villagePath(id.toString())
                || id.getNamespace().equals("zens_better_pillager_outposts") && (id.getPath().startsWith("plot_")
                    || id.getPath().startsWith("yard_") || id.getPath().startsWith("wall_") || id.getPath().startsWith("belt_")))
                .orElse(false)) return false;
        // Native protected-block filters only discard writes, just like rot processors.
        return access.terrainDiffusion$processors().value().list().stream().allMatch(processor ->
                processor.getClass()==net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor.class
                        || processor.getClass()==net.minecraft.world.level.levelgen.structure.templatesystem.ProtectedBlockProcessor.class
                        || processor.getClass()==net.minecraft.world.level.levelgen.structure.templatesystem.BlockRotProcessor.class);
    }
    private static ComponentGeometry.Footprint occupied(StructurePiece piece) {
        if (piece.getClass()!=PoolElementStructurePiece.class) return null;
        var pool=(PoolElementStructurePiece)piece;
        if (pool.getElement().getProjection()!=StructureTemplatePool.Projection.RIGID) return null;
        var local=template(pool.getElement(),((PoolElementPieceAccess)pool).terrainDiffusion$templates(),true);
        if (local==null) local=airMarker(pool);
        if (local==null) return null;
        int rotation=switch(pool.getRotation()) { case NONE -> 0; case CLOCKWISE_90 -> 1; case CLOCKWISE_180 -> 2; case COUNTERCLOCKWISE_90 -> 3; };
        return local.at(rotation,pool.getPosition().getX(),pool.getPosition().getY(),pool.getPosition().getZ());
    }
    private static boolean hasBlocks(StructurePoolElement element,StructureTemplateManager manager,boolean support) {
        // FeaturePoolElement's 1x1 box is a feature origin, not a building/foundation envelope.
        if (element==EmptyPoolElement.INSTANCE || element.getClass()==FeaturePoolElement.class) return false;
        if (element.getClass()==ListPoolElement.class) {
            for (var child:((ListPoolElementsAccess)element).terrainDiffusion$elements()) if (hasBlocks(child,manager,support)) return true;
            return false;
        }
        var footprint=template(element,manager);
        return footprint==null || (support ? footprint.needsSupport() : footprint.hasWrites());
    }
    private static ComponentGeometry.Footprint template(StructurePoolElement element,StructureTemplateManager manager) {
        return template(element,manager,false);
    }
    private static ComponentGeometry.Footprint template(StructurePoolElement element,StructureTemplateManager manager,boolean calcite) {
        Templates result=templateData(element,manager,calcite);
        return result==null ? null : element.getClass()==LegacySinglePoolElement.class ? result.legacy() : result.single();
    }
    private static Templates templateData(StructurePoolElement element,StructureTemplateManager manager) {
        return templateData(element,manager,false);
    }
    // Calcite recognition affects only new assembly checks and policy 7+ ground masks.
    private static Templates templateData(StructurePoolElement element,StructureTemplateManager manager,boolean calcite) {
        if (!auditedSingle(element.getClass())) return null;
        var single=(SinglePoolTemplateAccess)element;
        // Unknown transforms may move blocks or turn AIR into solids. Retain conservative envelopes.
        var list=single.terrainDiffusion$processors().value();
        if (!list.list().isEmpty()) {
            var rule=geometryRule(list);
            if (rule!=GeometryRule.MOSS && !(calcite && rule==GeometryRule.CALCITE)) return null;
        }
        return inspectTemplate(single.terrainDiffusion$template(manager));
    }
    private static Templates inspectTemplate(StructureTemplate template) {
        Templates result;
        synchronized (CACHE) {
            result=CACHE.computeIfAbsent(template,key -> {
                var legacySolid=new HashSet<PlacementGeometry.Voxel>();
                var singleSolid=new HashSet<PlacementGeometry.Voxel>();
                var singleAir=new HashSet<PlacementGeometry.Voxel>();
                var soilFloor=new TreeMap<Long,Set<net.minecraft.world.level.block.state.BlockState>>();
                int width=key.getSize().getX(),depth=key.getSize().getZ();
                boolean bounded=width>0 && depth>0 && (long)width*depth<=65536;
                BitSet plain=new BitSet(),blocked=new BitSet();
                // Union all palettes. AIR in a Single (including MMV's wrapper) can destroy a wall.
                for (var palette:((StructureTemplatePaletteAccess)key).terrainDiffusion$palettes()) for (var block:palette.blocks()) {
                    String state=BuiltInRegistries.BLOCK.getKey(block.state().getBlock()).toString();
                    String replacement=block.nbt()==null ? null : block.nbt().getString("final_state");
                    var voxel=new PlacementGeometry.Voxel(block.pos().getX(),block.pos().getY(),block.pos().getZ());
                    if (bounded && (!block.state().isAir() || block.nbt()!=null)) {
                        int index=voxel.z()*width+voxel.x();
                        if (voxel.x()<0 || voxel.z()<0 || voxel.x()>=width || voxel.z()>=depth) bounded=false;
                        else if (voxel.y()==0 && block.nbt()==null && TemplateGroundProcessor.plainSoil(block.state()))
                            plain.set(index);
                        else blocked.set(index);
                    }
                    if (voxel.y()==0 && soil(block.state()))
                        soilFloor.computeIfAbsent(StructureTerrain.key(voxel.x(),voxel.z()),ignored -> new HashSet<>())
                                .add(block.state());
                    if (ComponentGeometry.write(state,replacement,true)==ComponentGeometry.Write.SOLID) legacySolid.add(voxel);
                    switch (ComponentGeometry.write(state,replacement,false)) {
                        case SOLID -> singleSolid.add(voxel);
                        case AIR -> singleAir.add(voxel);
                        default -> { }
                    }
                }
                var floors=soilFloor.entrySet().stream().map(entry -> new SoilFloor(
                        (int)(entry.getKey()>>32),(int)(long)entry.getKey(),Set.copyOf(entry.getValue()))).toList();
                GroundLayout layout=null;
                plain.andNot(blocked);
                if (bounded && !plain.isEmpty() && !blocked.isEmpty() && legacySolid.size()<=65536) {
                    var exterior=ComponentGeometry.exterior(width,depth,plain);
                    if (!exterior.isEmpty()) {
                        var contacts=new HashSet<PlacementGeometry.Voxel>();
                        for (var v:legacySolid) if (v.y()<=1 && !exterior.get(v.z()*width+v.x())) contacts.add(v);
                        var pads=ComponentGeometry.groundMask(new PlacementGeometry.Occupied(contacts),1);
                        if (pads!=null) layout=new GroundLayout(width,exterior,pads);
                    }
                }
                return new Templates(new ComponentGeometry.Footprint(legacySolid,Set.of()),new ComponentGeometry.Footprint(singleSolid,singleAir),new HashMap<>(),floors,layout);
            });
        }
        return result;
    }
    private static GeometryRule geometryRule(net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList list) {
        synchronized(PROCESSORS) {
            return PROCESSORS.computeIfAbsent(list,key -> {
                if(key.list().size()!=1 || key.list().getFirst().getClass()!=
                        net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor.class) return GeometryRule.UNKNOWN;
                var encoded=net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType.SINGLE_CODEC
                        .encodeStart(com.mojang.serialization.JsonOps.INSTANCE,key.list().getFirst()).result().orElse(null);
                if (encoded==null) return GeometryRule.UNKNOWN;
                if (MossProcessorGeometry.preservesFootprint(encoded)) {
                    StructurePlacementRuntime.count("component geometry","moss-preserving processor list audited");
                    return GeometryRule.MOSS;
                }
                if (!MossProcessorGeometry.calciteGround(encoded)) return GeometryRule.UNKNOWN;
                StructurePlacementRuntime.count("component geometry","calcite ground processor list audited");
                return GeometryRule.CALCITE;
            });
        }
    }
    // 4.1.1 may insert FollowFloorProcessor even with an empty processor list. Check each element.
    private static ComponentGeometry.Footprint airMarker(PoolElementStructurePiece pool) {
        var element=pool.getElement();
        if (version(element.getClass())!=Version.AREA_411
                || element.getProjection()!=StructureTemplatePool.Projection.RIGID) return null;
        var access=(SinglePoolTemplateAccess)element;
        var id=access.terrainDiffusion$templateIdentity().left().orElse(null);
        if (id==null || !id.getNamespace().equals("mmv") || !id.getPath().startsWith("1_21_0/mobs/")
                || !access.terrainDiffusion$processors().value().list().isEmpty()) return null;
        try {
            var area=element.getClass().getMethod("moogs_structures_getAdaptationArea").invoke(element);
            if (!(area instanceof Optional<?> value) || value.isPresent()) return null;
        } catch (ReflectiveOperationException | SecurityException unavailable) { return null; }
        var manager=((PoolElementPieceAccess)pool).terrainDiffusion$templates();
        var mask=inspectTemplate(access.terrainDiffusion$template(manager)).single();
        return mask.hasWrites() && !mask.needsSupport() ? mask : null;
    }
    private static boolean auditedSingle(Class<?> type) {
        return type==LegacySinglePoolElement.class || type==SinglePoolElement.class || version(type)==Version.LEGACY_342;
    }
    private static Version version(Class<?> type) {
        if (!type.getName().equals(VERSIONED)) return Version.UNKNOWN;
        return AUDITED.computeIfAbsent(type,key -> matches(key,VERSIONED_BYTES) ? Version.LEGACY_342
                : matches(key,VERSIONED_411_BYTES) ? Version.AREA_411 : Version.UNKNOWN);
    }
    private static boolean matches(Class<?> type,Map<String,String> expected) {
        try {
            for (var entry:expected.entrySet()) try (var input=type.getResourceAsStream("/"+entry.getKey())) {
                if (input==null || !HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(input.readAllBytes())).equals(entry.getValue())) return false;
            }
            return true;
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException | SecurityException unavailable) { return false; }
    }
}
