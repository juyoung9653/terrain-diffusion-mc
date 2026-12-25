package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.compat.snow.NaturalSnowCover;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/** Native matching and water spread with a recording level. Never writes to the server world. */
final class TerrainSlabBackportAudit {
    private TerrainSlabBackportAudit() { }

    static void runIfSupported(ServerLevel level) throws Exception {
        var mod = ModList.get().getModContainerById("terrain_slabs").orElseThrow();
        if (!"3.5.2-ts.1".equals(mod.getModInfo().getVersion().toString())) return;

        Class<?> config = Class.forName("net.countered.terrainslabs.platform.neoforge.PlatformConfigHooksImpl");
        for (String field : new String[]{"enableAutomaticSlabMatching", "fluidsDestroyGeneration"}) {
            require(config.getField(field).getBoolean(null), "fixture requires " + field + "=true");
        }
        var get = Class.forName("net.countered.terrainslabs.block.ModSlabsMap")
                .getMethod("getSlabForBlock", Block.class);
        require(get.invoke(null, Blocks.CUT_SANDSTONE) == Blocks.CUT_SANDSTONE_SLAB, "cut sandstone mismatch");
        for (Block block : new Block[]{Blocks.OAK_PLANKS, Blocks.BRICKS, Blocks.QUARTZ_BLOCK}) {
            require(get.invoke(null, block) == null, "unexpected automatic match for " + block);
        }

        BlockState dirt = ((Block) get.invoke(null, Blocks.DIRT)).defaultBlockState();
        var generated = (BooleanProperty) dirt.getBlock().getStateDefinition().getProperty("generated");
        BlockState bottom = dirt.setValue(generated, true).setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                .setValue(SlabBlock.WATERLOGGED, false);
        var spread = FlowingFluid.class.getDeclaredMethod("spreadTo", LevelAccessor.class, BlockPos.class,
                BlockState.class, Direction.class, FluidState.class);
        spread.setAccessible(true);
        int cases = 0;
        for (int depth : new int[]{1, 7}) {
            FluidState flow = Fluids.FLOWING_WATER.getFlowing(depth, false);
            for (BlockState initial : new BlockState[]{bottom, bottom.setValue(generated, false),
                    bottom.setValue(SlabBlock.TYPE, SlabType.TOP), bottom.setValue(SlabBlock.WATERLOGGED, true),
                    bottom.setValue(SlabBlock.TYPE, SlabType.DOUBLE)}) {
                var at = new AtomicReference<>(initial);
                var pos = new BlockPos(7, 160, -516);
                var recording = Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                        new Class<?>[]{LevelAccessor.class}, (proxy, method, args) -> switch (method.getName()) {
                            case "setBlock" -> {
                                require(pos.equals(args[0]), "water spread to unexpected position");
                                at.set((BlockState) args[1]);
                                yield true;
                            }
                            case "getBlockState" -> at.get();
                            case "getFluidState" -> at.get().getFluidState();
                            case "isClientSide" -> false;
                            case "scheduleTick" -> null;
                            default -> throw new AssertionError("Unexpected water operation: " + method.getName());
                        });
                spread.invoke(Fluids.FLOWING_WATER, recording, pos, initial, Direction.NORTH, flow);
                require(at.get() == (initial == bottom ? flow.createLegacyBlock() : initial),
                        "water level " + depth + " changed " + initial + " to " + at.get());
                cases++;
            }
        }
        checkPlantSnow(level, bottom);
        System.out.println("TerrainSlabBackportAudit: PASS settings=2 autoMatching=4 spreadToCases=" + cases);
    }

    private static void checkPlantSnow(ServerLevel level, BlockState support)
            throws Exception {
        var mods = ModList.get();
        if (!mods.isLoaded("snowrealmagic") || !mods.isLoaded("columnrotationsync")) return;
        var place = Class.forName("snownee.snow.Hooks").getMethod("placeLayersOn", net.minecraft.world.level.Level.class,
                BlockPos.class, int.class, boolean.class, BlockPlaceContext.class,
                boolean.class, boolean.class);
        level.getServer().submit(() -> {
            // Only use air in the already-generated diagnostic chunk (0,-33).
            BlockPos base = new BlockPos(7, level.getMaxBuildHeight() - 8, -516);
            BlockPos plant = base.above();
            require(level.isEmptyBlock(base) && level.isEmptyBlock(plant), "snow test space occupied");
            try {
                level.setBlock(base, support, 2);
                level.setBlock(plant, Blocks.SHORT_GRASS.defaultBlockState(), 2);
                var hit = new BlockHitResult(Vec3.atCenterOf(base),
                        Direction.UP, base, false);
                var context = new BlockPlaceContext(level, null,
                        InteractionHand.MAIN_HAND, new ItemStack(Blocks.SNOW), hit);
                boolean placed = (Boolean) place.invoke(null, level, base, 1, false, context, false, false);
                BlockState result = level.getBlockState(plant);
                var raw = NaturalSnowCover.raw(level, plant, result);
                require(level.getBlockState(base).is(support.getBlock()), "snow removed the supporting slab");
                require(raw.is(Blocks.SHORT_GRASS), "snow removed the plant: " + result);
                System.out.println("TerrainSlabSnowAudit: PASS plantPreserved=true slabPreserved=true placed="
                        + placed + " state=" + result);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Snow placement call failed", failure);
            } finally {
                level.setBlock(plant, Blocks.AIR.defaultBlockState(), 2);
                level.setBlock(base, Blocks.AIR.defaultBlockState(), 2);
            }
            return true;
        }).get(30, TimeUnit.SECONDS);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
