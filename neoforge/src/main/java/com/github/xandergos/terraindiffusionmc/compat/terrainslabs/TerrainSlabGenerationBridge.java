package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import com.github.xandergos.terraindiffusionmc.compat.streams.StreamsStructureShieldMixinPlugin;
import com.github.xandergos.terraindiffusionmc.world.river.WorldNaturalRiverState;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLLoader;
import org.slf4j.LoggerFactory;

/** Optional integration. Only Terrain Slabs 3.1.2 uses TerrainSlabRiverFeatureMixin. */
@EventBusSubscriber(modid = TerrainDiffusionMc.FML_MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class TerrainSlabGenerationBridge {
    private static final String API = "net.countered.terrainslabs.api.TerrainSlabGenerationApi";

    private TerrainSlabGenerationBridge() { }

    @SubscribeEvent
    public static void setup(FMLCommonSetupEvent event) {
        var mods = FMLLoader.getLoadingModList().getMods();
        boolean streams = StreamsStructureShieldMixinPlugin.hasStartupAdapter();
        if (!streams && mods.stream().anyMatch(mod -> "streamsreflowing".equals(mod.getModId()))) return;
        if (mods.stream().noneMatch(mod -> "terrain_slabs".equals(mod.getModId())
                && (streams ? !"3.1.2".equals(mod.getVersion().toString())
                            : "3.5.2-ts.2".equals(mod.getVersion().toString())))) return;
        event.enqueueWork(() -> register(streams));
    }

    private static void register(boolean streams) {
        Class<?> api;
        try {
            api = Class.forName(API);
        } catch (ClassNotFoundException absent) {
            // Other releases without the optional API keep their own generation rules.
            return;
        }

        try {
            Class<?> resolver = Class.forName(API + "$MaterialResolver");
            // The native profile also enables ocean risers. Without Streams only veto
            // isolated dry steps, leaving submerged candidates and materials untouched.
            var material = streams ? MethodHandles.lookup().findStatic(TerrainSlabSurface.class, "material",
                    MethodType.methodType(BlockState.class, LevelAccessor.class, BlockPos.class, BlockState.class))
                    : MethodHandles.dropArguments(MethodHandles.identity(BlockState.class), 0,
                            LevelAccessor.class, BlockPos.class);
            ToIntFunction<WorldGenLevel> profile = streams ? level -> WorldNaturalRiverState.version(level.getLevel())
                    : level -> 0;
            BiPredicate<WorldGenLevel, BlockPos> protect = streams ? TerrainSlabRiverGuard::protects
                    : TerrainSlabContour::protectsDrySurface;
            api.getMethod("register", String.class, ToIntFunction.class, BiPredicate.class, resolver)
                    .invoke(null, TerrainDiffusionMc.FML_MOD_ID, profile, protect,
                            MethodHandleProxies.asInterfaceInstance(resolver, material));
            LoggerFactory.getLogger(TerrainSlabGenerationBridge.class)
                    .info(streams ? "Registered Terrain Slabs generation API for TD river profiles, protection and surface materials"
                            : "Registered Terrain Slabs generation API for TD dry surface contours");
        } catch (ReflectiveOperationException | IllegalArgumentException failure) {
            throw new IllegalStateException("Incompatible Terrain Slabs generation API", failure);
        }
    }
}
