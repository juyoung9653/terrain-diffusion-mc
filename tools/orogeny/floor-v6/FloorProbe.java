import java.util.Arrays;

/** A small owner chunk with a halo in the plan, like the BCC scratch pass. */
public final class FloorProbe {
    static final int X = 7, Z = 8, TOP = 65, PLAN = 62;

    static ChunkAccess column(Blocks floor, int y, boolean lake) {
        ChunkAccess chunk = new ServerLevel();
        var tile = new OrogenyWaterTile(-1, -1, 18, 18);
        LocalTerrainProvider.tile = tile;
        tile.waterY[Z + 1][X + 1] = TOP;
        tile.surfaceY[Z + 1][X + 1] = PLAN;
        tile.isLake[Z + 1][X + 1] = lake;
        tile.downstreamX[Z + 1][X + 1] = 1;
        tile.channelWidth[Z + 1][X + 1] = 4;
        for (int i = 1; i <= y; i++) chunk.set(i, i == y ? floor : Blocks.STONE);
        return chunk;
    }

    static void place(ChunkAccess chunk) {
        OrogenyRiverWaterPlacer.place(chunk, LocalTerrainProvider.tile, 5);
    }

    static void assertFlow(ChunkAccess chunk, int y, SurfaceRiverCurrents.Entry expected) {
        var pos = new BlockPos(X, y, Z);
        var vanilla = new Vec3(-.1, -.4, .2);
        var fluid = chunk.getBlockState(pos).getFluidState();
        var flow = SurfaceRiverCurrents.flow(chunk, pos, fluid, vanilla);
        if (expected == null) {
            assert flow == vanilla;
            return;
        }
        assert flow.x == expected.flowX() && flow.y == vanilla.y && flow.z == expected.flowZ();
        assert flow.x > 0 && flow.z == 0;
        double speed = Math.hypot(flow.x, flow.z);
        assert RiverPlayerDrift.impulseScale(speed, true, .2, .8) > 0;
        assert RiverPlayerDrift.impulseScale(speed, false, .8, .8) > 0;
    }

    public static void main(String[] args) {
        int cases = 0;
        for (var floor : new Blocks[]{Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.MYCELIUM, Blocks.SNOW_BLOCK,
                Blocks.POWDER_SNOW, Blocks.DIRT, Blocks.GRAVEL, Blocks.STONE, Blocks.MUD, Blocks.CLAY, Blocks.SAND}) {
            var expected = switch (floor) {
                case GRASS_BLOCK, PODZOL, MYCELIUM -> Blocks.DIRT;
                case SNOW_BLOCK, POWDER_SNOW -> Blocks.GRAVEL;
                default -> floor;
            };
            var cutTurf = column(Blocks.STONE, TOP, false);
            cutTurf.set(PLAN, floor);
            place(cutTurf);
            assert cutTurf.at(PLAN) == expected && cutTurf.at(PLAN+1) == Blocks.WATER;
            for (int actual = PLAN - 8; actual < TOP; actual++) {
                var chunk = column(floor, actual, false);
                chunk.set(actual + 1, Blocks.SNOW);
                place(chunk);
                assert chunk.at(actual) == expected;
                for (int y = actual + 1; y <= TOP; y++) assert chunk.at(y) == Blocks.WATER;
                assert SurfaceRiverCurrents.get(chunk, X, Z).bedY() == actual;
                chunk.current = null;
                Arrays.fill(chunk.reads, 0);
                SurfaceRiverCurrents.record(chunk, X, Z, PLAN, TOP, LocalTerrainProvider.tile, 5);
                assert SurfaceRiverCurrents.get(chunk, X, Z).bedY() == actual;
                for (int y = actual; y <= TOP; y++) assert chunk.reads[y] == 1;
                assert chunk.reads[actual - 1] == 0;
                var current = SurfaceRiverCurrents.get(chunk, X, Z);
                assert OrogenyRiverWaterPlacer.inChannel(LocalTerrainProvider.tile, new BlockPos(X,actual,Z));
                assert !OrogenyRiverWaterPlacer.inChannel(LocalTerrainProvider.tile, new BlockPos(X+1,actual,Z));
                assert !OrogenyRiverWaterPlacer.inChannel(LocalTerrainProvider.tile, new BlockPos(X,TOP+1,Z));
                assertFlow(chunk, TOP, current);

                // Terrain Slabs decorates after the carver. The shallowest cases put a slab at the surface.
                chunk.set(actual + 1, Blocks.WET_SLAB);
                chunk.current = null;
                SurfaceRiverCurrents.record(chunk, X, Z, PLAN, TOP, LocalTerrainProvider.tile, 5);
                assert current.equals(SurfaceRiverCurrents.get(chunk, X, Z));
                assert chunk.at(actual) == expected;
                for (int y = actual + 1; y <= TOP; y++) {
                    assert chunk.at(y) == (y == actual + 1 ? Blocks.WET_SLAB : Blocks.WATER);
                    assertFlow(chunk, y, current);
                }
                for (var invalid : new Blocks[]{Blocks.DRY_SLAB, Blocks.TOP_SLAB, Blocks.OTHER_WET}) {
                    chunk.set(TOP, invalid);
                    assert !SurfaceRiverCurrents.carriesWater(invalid.state);
                    assertFlow(chunk, TOP, null);
                    chunk.current = null;
                    SurfaceRiverCurrents.record(chunk, X, Z, PLAN, TOP, LocalTerrainProvider.tile, 5);
                    assert SurfaceRiverCurrents.get(chunk, X, Z) == null;
                }
                cases++;
            }
        }
        // Simulate turf left by a later feature at different water depths.
        for (int y = PLAN - 8; y < TOP; y++) {
            var late = column(Blocks.DIRT, y, false);
            place(late);
            var current = SurfaceRiverCurrents.get(late, X, Z);
            late.set(y, Blocks.GRASS_BLOCK);
            late.set(y + 1, Blocks.WET_GRASS_SLAB);
            RegionalBedMaterial.finish(late, late);
            assert late.at(y) == Blocks.DIRT && late.at(y + 1) == Blocks.WET_SLAB;
            assertFlow(late, y + 1, current);
            late.set(y + 1, Blocks.MANUAL_GRASS_SLAB);
            RegionalBedMaterial.finish(late, late);
            assert late.at(y + 1) == Blocks.MANUAL_GRASS_SLAB;
        }
        var shallow = column(Blocks.DIRT, TOP - 1, false);
        place(shallow);
        var surface = new BlockPos(X, TOP, Z);
        var proposal = Blocks.WET_GRASS_SLAB.state;
        shallow.set(TOP, Blocks.WET_SLAB);
        assert RegionalBedMaterial.blocksGrassSpread(proposal, shallow, surface);
        for (var other : new Blocks[]{Blocks.WET_SLAB, Blocks.DRY_SLAB, Blocks.TOP_SLAB,
                Blocks.MANUAL_GRASS_SLAB, Blocks.GRASS_BLOCK, Blocks.OTHER_WET})
            assert !RegionalBedMaterial.blocksGrassSpread(other.state, shallow, surface);
        for (var other : new Blocks[]{Blocks.MANUAL_GRASS_SLAB, Blocks.DRY_SLAB, Blocks.WATER, Blocks.DIRT}) {
            shallow.set(TOP, other);
            assert !RegionalBedMaterial.blocksGrassSpread(proposal, shallow, surface);
        }
        shallow.set(TOP, Blocks.WET_SLAB);
        WorldOrogenyRiverState.active = false;
        assert !RegionalBedMaterial.blocksGrassSpread(proposal, shallow, surface);
        WorldOrogenyRiverState.active = true;
        shallow.current = null;
        assert !RegionalBedMaterial.blocksGrassSpread(proposal, shallow, surface);
        var disconnected = column(Blocks.GRASS_BLOCK, PLAN, false);
        disconnected.set(TOP, Blocks.WATER);
        disconnected.set(PLAN+1, Blocks.WET_GRASS_SLAB);
        RegionalBedMaterial.finish(disconnected, disconnected);
        assert disconnected.at(PLAN) == Blocks.GRASS_BLOCK && disconnected.at(PLAN+1) == Blocks.WET_GRASS_SLAB;
        disconnected.set(TOP, Blocks.GRASS_BLOCK);
        RegionalBedMaterial.finish(disconnected, disconnected);
        assert disconnected.at(TOP) == Blocks.GRASS_BLOCK;

        var cut = column(Blocks.STONE, TOP + 4, false);
        place(cut);
        assert cut.at(TOP+3) == Blocks.AIR && cut.at(TOP+4) == Blocks.STONE;
        assert cut.at(TOP) == Blocks.WATER && cut.at(PLAN) == Blocks.STONE;
        var ford = column(Blocks.STONE, PLAN-9, false);
        place(ford);
        assert ford.at(TOP) == Blocks.STONE && SurfaceRiverCurrents.get(ford, X, Z) == null;
        ford.set(TOP, Blocks.GRASS_BLOCK);
        RegionalBedMaterial.finish(ford, ford);
        assert ford.at(TOP) == Blocks.GRASS_BLOCK;
        var lake = column(Blocks.STONE, PLAN-9, true);
        place(lake);
        assert lake.at(PLAN-8) == Blocks.GRAVEL && lake.at(TOP) == Blocks.WATER;
        assert SurfaceRiverCurrents.get(lake, X, Z) == null;
        var shore = column(Blocks.GRASS_BLOCK, TOP, true);
        place(shore);
        assert shore.at(TOP) == Blocks.GRASS_BLOCK;
        var boxed = column(Blocks.GRASS_BLOCK, TOP, true);
        var tile = LocalTerrainProvider.tile;
        tile.waterY[Z][X+1] = tile.waterY[Z+1][X] = tile.waterY[Z+1][X+2] = TOP-1;
        place(boxed);
        assert boxed.at(TOP) == Blocks.WATER && boxed.at(TOP-1) == Blocks.STONE;
        assert boxed.updated;
        WorldOrogenyRiverState.active = false;
        assert OrogenyRiverWaterPlacer.activeTile(boxed, X, Z) == null;
        System.out.println("11 cut materials and 11 submerged turf/slab depth checks, 13 spread controls passed");
        System.out.println(cases + " floor/depth, waterlogged slab, server flow and drift checks, ford, lake, bank, slab and inactive controls passed");
    }
}

enum Blocks {
    AIR, STONE, WATER, GRASS_BLOCK, DIRT, PODZOL, MYCELIUM, GRAVEL, SNOW, SNOW_BLOCK,
    POWDER_SNOW, ICE, MUD, CLAY, SAND, WET_SLAB, TOP_SLAB, DRY_SLAB, OTHER_WET, WET_GRASS_SLAB, MANUAL_GRASS_SLAB;
    final BlockState state = new BlockState(this);
    BlockState defaultBlockState() { return state; }
}

record SlabBlock(Blocks id) {
    String getNamespace() { return "terrain_slabs"; }
    String getPath() { return id==Blocks.WET_SLAB ? "dirt_slab" : "grass_slab"; }
}
class BuiltInRegistries {
    static final BuiltInRegistries BLOCK = new BuiltInRegistries();
    SlabBlock getKey(Object block) { return (SlabBlock)block; }
}
class TerrainSlabSurface {
    static boolean generated(BlockState state) { return state.id() != Blocks.MANUAL_GRASS_SLAB; }
    static BlockState withMaterial(BlockState state, String id, boolean supported) {
        assert state.id()==Blocks.WET_GRASS_SLAB && "dirt_slab".equals(id);
        return Blocks.WET_SLAB.state;
    }
}
class Heightmap { enum Types { OCEAN_FLOOR } }
enum SlabType { BOTTOM, TOP }
class BlockStateProperties { static final Object SLAB_TYPE = new Object(), SNOWY = new Object(); }
interface FluidState { boolean is(Blocks block); }
record BlockState(Blocks id) implements FluidState {
    boolean isAir() { return id == Blocks.AIR; }
    public boolean is(Blocks block) { return id == block; }
    boolean isSolid() { return !isAir() && !is(Blocks.WATER) && !is(Blocks.SNOW); }
    boolean canOcclude() { return isSolid(); }
    BlockState getFluidState() {
        return id==Blocks.WET_GRASS_SLAB || id==Blocks.MANUAL_GRASS_SLAB ||
                id==Blocks.WET_SLAB || id==Blocks.TOP_SLAB || id==Blocks.OTHER_WET ? Blocks.WATER.state : this;
    }
    boolean isSource() { return id == Blocks.WATER; }
    Object getBlock() {
        return id==Blocks.WET_GRASS_SLAB || id==Blocks.MANUAL_GRASS_SLAB ||
                id==Blocks.WET_SLAB || id==Blocks.DRY_SLAB || id==Blocks.TOP_SLAB ? new SlabBlock(id) : id;
    }
    java.util.Optional<Boolean> getOptionalValue(Object property) {
        return java.util.Optional.empty();
    }
    SlabType getValue(Object prop) {
        assert prop == BlockStateProperties.SLAB_TYPE;
        return id==Blocks.TOP_SLAB ? SlabType.TOP : SlabType.BOTTOM;
    }
    boolean isEmpty() { return !is(Blocks.WATER); }
}
class FluidTags { static final Blocks WATER = Blocks.WATER; }
class Vec3 { double x,y,z; Vec3(double x, double y, double z) { this.x=x; this.y=y; this.z=z; } }
class BlockPos {
    int x, y, z;
    BlockPos(int x, int y, int z) { this.x=x; this.y=y; this.z=z; }
    int getX() { return x; }
    int getY() { return y; }
    int getZ() { return z; }
    BlockPos atY(int b) { return new BlockPos(x,b,z); }
    BlockPos above() { return offset(0,1,0); }
    BlockPos below(int n) { return offset(0,-n,0); }
    BlockPos offset(int a,int b,int c) { return new BlockPos(x+a,y+b,z+c); }
    BlockPos immutable() { return new BlockPos(x,y,z); }
    MutableBlockPos mutable() { return new MutableBlockPos().set(x,y,z); }
    static class MutableBlockPos extends BlockPos {
        MutableBlockPos() { super(0,0,0); }
        MutableBlockPos set(int a,int b,int c) { x=a; y=b; z=c; return this; }
        MutableBlockPos setY(int b) { y=b; return this; }
    }
}
interface LevelReader { }
interface WorldGenLevel extends LevelReader {
    default int getSeaLevel() { return 45; }
    default WorldGenLevel getLevel() { return this; }
    BlockState getFluidState(BlockPos pos);
}
interface BlockGetter { }
class ServerLevel extends ChunkAccess {
    ServerLevel getChunkSource() { return this; }
    ChunkAccess getChunkNow(int x, int z) { return x==0 && z==0 ? this : null; }
}
class ChunkAccess implements WorldGenLevel, BlockGetter, SurfaceRiverCurrents.Holder {
    final Blocks[][][] data = new Blocks[16][128][16];
    final int[] reads = new int[128];
    boolean updated;
    SurfaceRiverCurrents.Storage current;
    public SurfaceRiverCurrents.Storage terrainDiffusion$surfaceCurrents() { return current; }
    public void terrainDiffusion$setSurfaceCurrents(SurfaceRiverCurrents.Storage s) { current=s; }
    public BlockState getFluidState(BlockPos pos) { return getBlockState(pos); }
    void setUnsaved(boolean v) {}
    ChunkAccess getPos() { return this; }
    int getMinBlockX() { return 0; }
    int getMinBlockZ() { return 0; }
    int getBlockX(int x) { return x; }
    int getBlockZ(int z) { return z; }
    int getMinBuildHeight() { return 0; }
    int getMaxBuildHeight() { return 128; }
    int getHeight(Heightmap.Types t, int x, int z) { return FloorProbe.PLAN; }
    int getHeight() { return 128; }
    void set(int y,Blocks b) { data[FloorProbe.X][y][FloorProbe.Z]=b; }
    Blocks at(int y) { return getBlockState(new BlockPos(FloorProbe.X,y,FloorProbe.Z)).id(); }
    BlockState getBlockState(BlockPos p) {
        var block = data[p.x][p.y][p.z];
        reads[p.y]++;
        return (block == null ? Blocks.AIR : block).state;
    }
    void setBlockState(BlockPos p,BlockState state,boolean update) { data[p.x][p.y][p.z]=state.id(); }
    void markPosForPostprocessing(BlockPos pos) { updated=true; }
}
class LocalTerrainProvider {
    static OrogenyWaterTile tile;
    static OrogenyWaterTile getOrogenyWaterTile(int x, int z) { return tile; }
}
class WorldOrogenyRiverState {
    static boolean active = true;
    static boolean enabled(WorldGenLevel level) { return active; }
}
