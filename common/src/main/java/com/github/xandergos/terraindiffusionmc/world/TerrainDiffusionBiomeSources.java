package com.github.xandergos.terraindiffusionmc.world;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;

/** Recognizes TD settings through audited wrappers without bypassing their biome selection. */
public final class TerrainDiffusionBiomeSources {
    private static final String INJECTOR =
            "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource";
    private static final ClassValue<Optional<Method>> ROOT_ACCESS = new ClassValue<>() {
        @Override protected Optional<Method> computeValue(Class<?> type) {
            for (Class<?> parent = type; parent != null; parent = parent.getSuperclass()) {
                if (!parent.getName().equals(INJECTOR)) continue;
                try {
                    return Optional.of(parent.getMethod("rootDelegate"));
                } catch (NoSuchMethodException | SecurityException e) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        }
    };

    private TerrainDiffusionBiomeSources() { }

    /** For world identity/configuration only. Query biomes through the original source. */
    public static TerrainDiffusionBiomeSource find(BiomeSource source) {
        if (source instanceof TerrainDiffusionBiomeSource terrain) return terrain;
        if (source == null) return null;
        Optional<Method> accessor = ROOT_ACCESS.get(source.getClass());
        if (accessor.isEmpty()) return null;
        try {
            Object root = accessor.get().invoke(source);
            return root instanceof TerrainDiffusionBiomeSource terrain ? terrain : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    public static boolean isTerrainDiffusion(BiomeSource source) {
        return find(source) != null;
    }

    /** Lithostitched 1.8.1: at each layer collectPossibleBiomes advertises
     * (directDelegate.possibleBiomes + explicit injections) minus replaced holders.
     * An explicit injection may deliberately return a dormant ID of the TD root;
     * subtracting the root's advertised set would lose exactly those injections.
     * Only used for locate candidates; never call the root instead of the active resolver. */
    public static Set<Holder<Biome>> locateOutputs(BiomeSource active, TerrainDiffusionBiomeSource root,
                                                   Set<Holder<Biome>> producers) {
        if (active == root) return Set.copyOf(producers);
        var outputs = new HashSet<>(producers);
        record Layer(Set<Holder<Biome>> advertised, List<?> injected) { }
        var layers = new ArrayDeque<Layer>();
        var seen = new IdentityHashMap<BiomeSource, Boolean>();
        try {
            for (BiomeSource s = active; s != root;) {
                if (s == null || seen.put(s, true) != null) return Set.copyOf(active.possibleBiomes());
                Class<?> type = s.getClass();
                while (type != null && !type.getName().equals(INJECTOR)) type = type.getSuperclass();
                if (type == null) return Set.copyOf(active.possibleBiomes());
                var field = type.getDeclaredField("possibleBiomes");
                if (!field.trySetAccessible() || !(field.get(s) instanceof List<?> injected)) return Set.copyOf(active.possibleBiomes());
                layers.push(new Layer(s.possibleBiomes(), injected));
                s = (BiomeSource) type.getMethod("directDelegate").invoke(s);
            }
            for (var layer : layers) {
                outputs.retainAll(layer.advertised());
                for (var h : layer.advertised()) if (layer.injected().contains(h)) outputs.add(h);
            }
            return Set.copyOf(outputs);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // Unknown version or closed module: prefer unresolved advertised candidates
            // to a deceptively complete list. Every reported hit still needs a witness.
            return Set.copyOf(active.possibleBiomes());
        }
    }
}
