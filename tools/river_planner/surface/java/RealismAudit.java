package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.TerrainFindCommand;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Column;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceLakes.Lake;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** Versions 10 through 12. The planner determines where to look, never what the game actually placed. */
final class RealismAudit {
    private record Water(int x, int z, int bed, int water) {}
    private record Bank(int x, int z, int low, int high, int outerX, int outerZ) {}
    private record WetBlocks(int x, int z, int bed, int water, String material, String cap, int sourceBlocks,
                             List<String> column) {}
    private record RimBlocks(int x, int z, int low, List<String> materials, int outerX, int outerZ,
                             String outerBlock, boolean outerFlowing) {}
    private record Observation(List<WetBlocks> water, List<RimBlocks> banks, int leaks, int missingSources,
                               int openBeds, int currentMarkers, int unexpectedTops, int checkedBankBlocks) {}
    private record Geology(int cx, int cz, int minY, int maxY, int scanned, Map<String,Integer> ores,
                           Map<String,Integer> minerals, Map<String,List<Integer>> witnesses) {}

    private final Set<ChunkPos> extra = new LinkedHashSet<>();
    private final Set<ChunkPos> all = new LinkedHashSet<>();
    private final List<List<Integer>> geologyPoints = new ArrayList<>();
    private final List<BlockPos> witnesses = new ArrayList<>();
    private final Set<Water> wet = new LinkedHashSet<>();
    private final Set<Bank> banks = new LinkedHashSet<>();
    private final Set<ChunkPos> prepared = new HashSet<>();
    private final int size;
    private Lake lake;
    private int openDirections;
    private Observation first;
    private static final List<String> MINERALS = List.of("terrain-diffusion-mc:rock_salt",
            "terrain-diffusion-mc:native_sulfur", "terrain-diffusion-mc:gypsum");
    private static final String COMMAND = "td-find lake 64";

    private RealismAudit(int size) { this.size = size; }

    static boolean lake(Column c) { return c.active() && c.waterY() > c.groundY() && c.halfWidth() == 0; }
    Set<ChunkPos> extraSites() { return extra; }

    private static int[] coords(String name) {
        String text = System.getProperty(name, "");
        if (text.isEmpty()) return new int[0];
        int[] values = Arrays.stream(text.split(",")).mapToInt(Integer::parseInt).toArray();
        if (values.length % 2 != 0 || values.length > 8) throw new IllegalArgumentException("Bad coordinates " + name);
        return values;
    }

    /** Called only on the diagnostic worker, never wait for a terrain plan during a tick. */
    static RealismAudit prepare(ServerLevel level, int[] window, int size, Set<ChunkPos> rivers) throws Exception {
        var audit = new RealismAudit(size);
        int[] requested = coords("td.surfaceLake");
        int[] geology = coords("td.surfaceGeology");
        if (requested.length == 2) audit.prepareTile(level, requested[0], requested[1]);
        var candidates = SurfaceRiverService.knownLakes(level).stream().filter(l -> {
            if (requested.length == 2) return l.x() == requested[0] && l.z() == requested[1];
            int i = Math.floorDiv(l.x(),size) - window[0], j = Math.floorDiv(l.z(),size) - window[1];
            return i >= 0 && j >= 0 && i < window[2] && j < window[3];
        }).sorted(Comparator.comparingInt(Lake::x).thenComparingInt(Lake::z)).toList();
        for (Lake basin : candidates) {
            audit.prepareTile(level, basin.x(), basin.z());
            var centre = SurfaceRiverService.column(level,basin.x(),basin.z());
            if (!lake(centre) || centre.waterY() != basin.waterY()) continue;
            audit.lake = basin;
            audit.transects(level,basin,centre);
            break;
        }
        if (requested.length != 0 && audit.lake == null)
            throw new AssertionError("No still-water lake centred at " + Arrays.toString(requested));
        for (int i = 0; i < geology.length; i += 2) {
            audit.geologyPoints.add(List.of(geology[i],geology[i+1]));
            // Match the explicit sampling window and traversal order across independent profiles.
            for (int dz=-1; dz<=1; dz++) for (int dx=-1; dx<=1; dx++)
                audit.extra.add(new ChunkPos((geology[i] >> 4) + dx, (geology[i+1] >> 4) + dz));
        }
        audit.extra.removeAll(rivers);
        audit.all.addAll(rivers);
        audit.all.addAll(audit.extra);
        // Observation points must not change the scope of the ore or surface census.
        String points = System.getProperty("td.surfaceWitness", "");
        if (!points.isEmpty()) {
            int[] xyz = Arrays.stream(points.split(",")).mapToInt(Integer::parseInt).toArray();
            if (xyz.length % 3 != 0 || xyz.length > 96) throw new IllegalArgumentException("Bad witness coordinates");
            for (int i=0; i<xyz.length; i+=3) {
                var pos = new BlockPos(xyz[i],xyz[i+1],xyz[i+2]);
                if (level.isOutsideBuildHeight(pos.below(3)) || level.isOutsideBuildHeight(pos.above()))
                    throw new IllegalArgumentException("Witness outside world " + pos);
                audit.witnesses.add(pos);
                var centre = new ChunkPos(pos);
                if (!rivers.contains(centre)) audit.extra.add(centre);
            }
        }
        System.out.println("[TD-SURFACE] lake=" + audit.lake + " wet=" + audit.wet.size()
                + " banks=" + audit.banks.size() + " extra chunks=" + audit.extra);
        return audit;
    }

    private void prepareTile(ServerLevel level, int x, int z) throws Exception {
        var key = new ChunkPos(Math.floorDiv(x,size),Math.floorDiv(z,size));
        if (prepared.add(key)) SurfaceRiverService.prepare(level,x,z).get(300,TimeUnit.SECONDS);
    }

    /** Sample the centre and each cardinal shore. Do not force a whole valley for a long lake. */
    private void transects(ServerLevel level, Lake l, Column centre) throws Exception {
        var origin = new Water(l.x(),l.z(),centre.groundY(),l.waterY());
        extra.add(new ChunkPos(l.x() >> 4, l.z() >> 4));
        wet.add(origin);
        var lines = new ArrayList<Water>();
        for (int[] d : new int[][]{{1,0},{0,1},{-1,0},{0,-1}}) {
            Water prev = origin;
            boolean bank = false;
            for (int i = 1; i <= size/2; i++) {
                int x = l.x()+i*d[0], z = l.z()+i*d[1];
                prepareTile(level,x,z);
                Column next = SurfaceRiverService.column(level,x,z);
                if (lake(next) && next.waterY()==l.waterY()) {
                    prev = new Water(x,z,next.groundY(),next.waterY());
                    lines.add(prev);
                    continue;
                }
                // A tributary or adjacent basin is not a dry bank. Count it separately.
                if (next.active() && next.waterY() > next.groundY()) break;
                extra.add(new ChunkPos(prev.x >> 4, prev.z >> 4));
                extra.add(new ChunkPos(x >> 4, z >> 4));
                extra.add(new ChunkPos((x+d[0]) >> 4,(z+d[1]) >> 4));
                banks.add(new Bank(x,z,Math.max(prev.bed+1,l.waterY()-2),l.waterY(),x+d[0],z+d[1]));
                bank = true;
                break;
            }
            if (!bank) openDirections++;
        }
        for (var point : lines) if (extra.contains(new ChunkPos(point.x >> 4,point.z >> 4))) wet.add(point);
        if (banks.isEmpty()) throw new AssertionError("No closed bank on four lake transects: " + l);
    }

    private record Witness(List<Integer> xyz, List<String> blocks, int water, boolean source,
                           double flowX, double flowZ, double markerX, double markerZ) {}

    private List<Witness> observe(ServerLevel level) {
        return witnesses.stream().map(p -> {
            var blocks = List.of(p,p.below(),p.below(2),p.below(3),p.above(),p.north(),p.east(),p.south(),p.west())
                    .stream().map(q -> name(chunk(level,q.getX() >> 4,q.getZ() >> 4).getBlockState(q))).toList();
            var fluid = level.getFluidState(p);
            var flow = fluid.is(FluidTags.WATER) ? fluid.getFlow(level,p) : Vec3.ZERO;
            var marker = SurfaceRiverCurrents.get(chunk(level,p.getX() >> 4,p.getZ() >> 4),p.getX() & 15,p.getZ() & 15);
            return new Witness(List.of(p.getX(),p.getY(),p.getZ()),blocks,
                    fluid.is(FluidTags.WATER) ? fluid.getAmount() : 0,fluid.isSource(),
                    flow.x,flow.z,marker == null ? 0 : marker.flowX(),marker == null ? 0 : marker.flowZ());
        }).toList();
    }

    void start(ServerLevel level, Map<String,Object> report) throws Exception {
        if (!witnesses.isEmpty()) report.put("witnessInitial",observe(level));
        report.put("geologyPoints",geologyPoints);
        report.put("geologySites",all.stream().map(c -> List.of(c.x,c.z)).toList());
        report.put("lakeFound",lake != null);
        if (lake == null) return;
        report.put("lakePlan",lake);
        report.put("lakeOpenDirections",openDirections);
        first = measure(level);
        report.put("lakeInitial",first);
        var server = level.getServer();
        if (TerrainFindCommand.last(server) != null) throw new AssertionError("Unexpected stale search result");
        var source = server.createCommandSourceStack().withLevel(level)
                .withPosition(new Vec3(lake.x()+.5,lake.waterY()+1,lake.z()+.5)).withSuppressedOutput();
        report.put("findCommand",COMMAND);
        if (server.getCommands().getDispatcher().execute(COMMAND,source) != 1)
            throw new AssertionError("Lake search rejected");
    }

    void finish(ServerLevel level, Map<String,Object> report) {
        if (!witnesses.isEmpty()) report.put("witnessFinal",observe(level));
        // This is a block census after 100 actual ticking ticks, not feature placement telemetry.
        var geology = all.stream().map(c -> scan(chunk(level,c.x,c.z))).toList();
        report.put("geology",geology);
        if (WorldSurfaceRiverState.version(level) >= 11) {
            var counts = new TreeMap<String,Integer>();
            int plants = 0, unsupported = 0;
            for (var c : all) {
                var chunk = chunk(level,c.x,c.z);
                var pos = new BlockPos.MutableBlockPos();
                for (int z=c.getMinBlockZ(); z<=c.getMaxBlockZ(); z++)
                    for (int x=c.getMinBlockX(); x<=c.getMaxBlockX(); x++) {
                        int ground = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                        for (int y=Math.max(chunk.getMinBuildHeight(),ground-4);
                             y<=Math.min(ground+3,chunk.getMaxBuildHeight()-1); y++) {
                            var state = chunk.getBlockState(pos.set(x,y,z));
                            if (state.isAir()) continue;
                            counts.merge(name(state),1,Integer::sum);
                            // Only plants whose survival checks are confined to this column.
                            if (state.getBlock() instanceof net.minecraft.world.level.block.SaplingBlock
                                    || state.is(net.minecraft.world.level.block.Blocks.FERN)
                                    || state.is(net.minecraft.world.level.block.Blocks.LARGE_FERN)
                                    || state.is(net.minecraft.world.level.block.Blocks.MOSS_CARPET)
                                    || state.is(net.minecraft.world.level.block.Blocks.LILY_PAD)) {
                                plants++;
                                if (!state.canSurvive(level,pos)) unsupported++;
                            }
                        }
                    }
            }
            report.put("surfaceCensus", Map.of("columns",all.size()*256, "blocks",counts,
                    "plants",plants, "unsupported",unsupported));
            if (unsupported > 0) throw new AssertionError("Unsupported ground cover: " + unsupported);
        }
        if (lake == null) return;
        Observation last = measure(level);
        report.put("lakeFinal",last);
        var found = TerrainFindCommand.last(level.getServer());
        if (found != null) report.put("findResult",found);
        if (last.leaks != 0 || last.openBeds != 0 || last.missingSources != 0 || last.unexpectedTops != 0
                || last.currentMarkers != 0 || !last.equals(first))
            throw new AssertionError("Lake seal or water changed; compare lakeInitial and lakeFinal in the receipt");
        if (found == null || !"blocks".equals(found.evidence()) || !"lake".equals(found.kind()) || found.distance()!=0
                || found.x()!=lake.x() || found.z()!=lake.z() || found.y()!=lake.waterY())
            throw new AssertionError("Search did not confirm lake blocks: " + found);
    }

    private static LevelChunk chunk(ServerLevel level,int cx,int cz) {
        var chunk = level.getChunkSource().getChunkNow(cx,cz);
        if (chunk == null) throw new AssertionError("Missing forced audit chunk " + cx + "," + cz);
        return chunk;
    }

    private static String name(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private Observation measure(ServerLevel level) {
        var waters = new ArrayList<WetBlocks>();
        var rims = new ArrayList<RimBlocks>();
        int leaks=0, missing=0, beds=0, currents=0, tops=0, checked=0;
        for (var p : wet) {
            var chunk = chunk(level,p.x >> 4,p.z >> 4);
            var pos = new BlockPos(p.x,p.water,p.z);
            var bed = chunk.getBlockState(pos.atY(p.bed));
            for (int y=p.bed-2;y<=p.bed;y++) {
                var state = chunk.getBlockState(pos.atY(y));
                if (!state.blocksMotion() || !state.getFluidState().isEmpty()) beds++;
            }
            if (SurfaceRiverCurrents.get(chunk,p.x & 15,p.z & 15)!=null) currents++;
            var cap = chunk.getBlockState(pos);
            int sources=0;
            for (int y=p.bed+1; y<=p.water; y++) {
                if (y==p.water && cap.is(BlockTags.ICE)) continue;
                var fluid = chunk.getFluidState(pos.atY(y));
                if (fluid.is(FluidTags.WATER) && fluid.isSource()) sources++;
                else missing++;
            }
            if (chunk.getFluidState(pos.above()).is(FluidTags.WATER)) tops++;
            var column = new ArrayList<String>();
            for (int y=p.bed-2; y<=p.water; y++) column.add(name(chunk.getBlockState(pos.atY(y))));
            waters.add(new WetBlocks(p.x,p.z,p.bed,p.water,name(bed),name(cap),sources,column));
        }
        for (var bank : banks) {
            var chunk = chunk(level,bank.x >> 4,bank.z >> 4);
            var materials = new ArrayList<String>();
            for (int y=bank.low; y<=bank.high; y++) {
                var state = chunk.getBlockState(new BlockPos(bank.x,y,bank.z));
                materials.add(name(state));
                checked++;
                if (!state.blocksMotion() || !state.getFluidState().isEmpty()) leaks++;
            }
            var outer = chunk(level,bank.outerX >> 4,bank.outerZ >> 4).getBlockState(
                    new BlockPos(bank.outerX,bank.high,bank.outerZ));
            var fluid = outer.getFluidState();
            rims.add(new RimBlocks(bank.x,bank.z,bank.low,materials,bank.outerX,bank.outerZ,
                    name(outer),fluid.is(FluidTags.WATER) && !fluid.isSource()));
        }
        return new Observation(waters,rims,leaks,missing,beds,currents,tops,checked);
    }

    private static Geology scan(LevelChunk chunk) {
        int x0=chunk.getPos().getMinBlockX(), z0=chunk.getPos().getMinBlockZ(), bottom=chunk.getMinBuildHeight();
        int top=chunk.getMaxBuildHeight()-1;
        for (int x=0;x<16;x++) for (int z=0;z<16;z++)
            top=Math.min(top,chunk.getHeight(Heightmap.Types.OCEAN_FLOOR,x,z)-GeologyModel.MIN_ROOF-1);
        if (top<bottom) throw new AssertionError("No underground volume in " + chunk.getPos());
        var ores = new TreeMap<String,Integer>();
        var minerals = new TreeMap<String,Integer>();
        for (var material : MINERALS) minerals.put(material,0);
        var witnesses = new TreeMap<String,List<Integer>>();
        var names = new IdentityHashMap<Block,String>();
        var cursor = new BlockPos.MutableBlockPos();
        for (int y=bottom;y<=top;y++) for (int z=z0;z<z0+16;z++) for (int x=x0;x<x0+16;x++) {
            var state=chunk.getBlockState(cursor.set(x,y,z));
            var id=names.computeIfAbsent(state.getBlock(),b -> state.is(Tags.Blocks.ORES)
                    || BuiltInRegistries.BLOCK.getKey(b).getPath().endsWith("_ore")
                    || MINERALS.contains(name(state)) ? name(state) : "");
            if (id.isEmpty()) continue;
            (MINERALS.contains(id) ? minerals : ores).merge(id,1,Integer::sum);
            if (!witnesses.containsKey(id)) witnesses.put(id,List.of(x,y,z));
        }
        return new Geology(chunk.getPos().x,chunk.getPos().z,bottom,top,(top-bottom+1)*256,ores,minerals,witnesses);
    }
}
