package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.pipeline.TerralithBiomeClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.CoarseBiomeHints;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyShowcaseProfile;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.LevelReader;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import java.util.stream.Collectors;

import static java.util.Map.entry;

public class TerrainDiffusionBiomeSource extends BiomeSource {
    public static final int DRYLAND_HABITAT_REVISION = 2;
    private static final Codec<String> SHOWCASE_CODEC = Codec.STRING.validate(name ->
            name.isEmpty() || EcologyClassifier.BIOMES.contains(name) ? DataResult.success(name)
                    : DataResult.error(() -> "Unknown ecology showcase biome: " + name));
    private static final Logger LOG = LoggerFactory.getLogger(TerrainDiffusionBiomeSource.class);
    private final AtomicBoolean ringSearchStarted = new AtomicBoolean();
    private final AtomicInteger completedRingSearches = new AtomicInteger();
    private final AtomicInteger searchedRingTiles = new AtomicInteger();
    private static final ResourceKey<Biome> FOREST_SPARSE = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "forest_sparse"));
    public static final ResourceKey<Biome> DRY_GROVE = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "dry_grove"));
    private static final ResourceKey<Biome> TAIGA_SPARSE = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "taiga_sparse"));
    private static final ResourceKey<Biome> SNOWY_TAIGA_SPARSE = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "snowy_taiga_sparse"));

    public static final MapCodec<TerrainDiffusionBiomeSource> CODEC = RecordCodecBuilder.mapCodec((instance) ->
            instance.group(
                    RegistryOps.retrieveGetter(Registries.BIOME),
                    Codec.BOOL.optionalFieldOf("terralith", false).forGetter(source -> source.terralith),
                    Codec.BOOL.optionalFieldOf("natural_biomes", false).forGetter(source -> source.naturalBiomes),
                    SHOWCASE_CODEC.optionalFieldOf("ecology_showcase", "").forGetter(source -> source.ecologyShowcase),
                    Codec.BOOL.optionalFieldOf("underground", false).forGetter(source -> source.underground),
                    Codec.intRange(0, 6).optionalFieldOf("underground_scale", 0).forGetter(source -> source.undergroundScale),
                    Codec.BOOL.optionalFieldOf("underground_rivers", false).forGetter(source -> source.undergroundRivers),
                    Codec.intRange(1, 3).optionalFieldOf("underground_river_version", 1)
                            .forGetter(source -> source.undergroundRiverVersion),
                    Codec.intRange(1, 2).optionalFieldOf("underground_profile_version", 1)
                            .forGetter(source -> source.undergroundProfileVersion),
                    Codec.intRange(1, 6).optionalFieldOf("biome_profile", 1)
                            .forGetter(source -> source.biomeProfile),
                    Codec.intRange(0, DRYLAND_HABITAT_REVISION).optionalFieldOf("habitat_revision", 0)
                            .forGetter(source -> source.habitatRevision)
            ).apply(instance, instance.stable(TerrainDiffusionBiomeSource::new)));


    private final HolderGetter<Biome> biomeLookup;
    private final boolean terralith;
    private final boolean naturalBiomes;
    private final String ecologyShowcase;
    private final boolean underground;
    private final boolean undergroundRivers;
    private final int undergroundRiverVersion;
    private final int undergroundProfileVersion;
    private final int biomeProfile;
    private final int habitatRevision;
    private volatile int undergroundScale;
    private final Map<Integer, Holder<Biome>> ecologicalBiomes;
    private final Map<Short, Holder<Biome>> terralithBiomes;
    private volatile TerralithBiomeClassifier.CaveRegions caveRegions;
    private static final boolean SEEDED_CAVE_REGIONS = Boolean.getBoolean("td.worldgen.experimentalCaveRegions");
    private final OptionalBiomeOverlay regionalOverlay;
    private final Map<Short, Holder<Biome>> independentCoasts;
    private final IndependentCaves independentCaves;
    private volatile Integer boundFloor;
    private final Set<Holder<Biome>> caveBiomes;
    private LocateMemory locateMemory;

    private record LocateMemory(BiomeSource active, LocalTerrainProvider provider, long generation, int scale, boolean legacySampling,
                                FastLocateSearch.BiomeSamples<Holder<Biome>, HeightmapData> samples) { }

    // Each server admits one locate worker. Source ownership also separates dimensions and reloads.
    synchronized FastLocateSearch.BiomeSamples<Holder<Biome>, HeightmapData> locateSamples(
            BiomeSource active, LocalTerrainProvider provider, long generation, int scale, boolean legacySampling) {
        if (locateMemory == null || locateMemory.active() != active || locateMemory.provider() != provider
                || locateMemory.generation() != generation || locateMemory.scale() != scale || locateMemory.legacySampling() != legacySampling) {
            locateMemory = new LocateMemory(active, provider, generation, scale, legacySampling, new FastLocateSearch.BiomeSamples<>());
        }
        return locateMemory.samples();
    }

    boolean fastLocateIsCave(Holder<Biome> biome) {
        return independentCaves != null ? independentCaves.contains(biome) : caveBiomes.contains(biome);
    }

    /** Locate-only producer palette. Do not narrow Minecraft's advertised possibleBiomes:
     * that set is also consumed by structure placement, features and biome injectors. */
    public Set<Holder<Biome>> locatePalette(BiomeSource active) {
        if (independentBiomes()) return TerrainDiffusionBiomeSources.locateOutputs(active, this, possibleBiomes());
        var outputs = new java.util.HashSet<Holder<Biome>>();
        boolean showcase = !ecologyShowcase.isEmpty();
        biomeIdMap.forEach((id, holder) -> {
            // Natural land always has an ecology/shore label. Vanilla fallback shares the
            // exact same negative smooth elevation; it can only supply the four ocean IDs.
            // 26 (badlands) and 29 (meadow) have map slots but no BiomeClassifier assignment.
            if (naturalBiomes ? EcologyShowcaseProfile.isVanillaOcean(id) : id != 26 && id != 29) outputs.add(holder);
        });
        if (showcase) outputs.add(showcaseBiome()); else outputs.addAll(ecologicalBiomes.values());
        terralithBiomes.forEach((id, holder) -> {
            if (TerralithBiomeClassifier.isEstuary(id)) return; // no selectSurface path calls pick("estuary")
            if (showcase ? EcologyShowcaseProfile.retainsTerrainBiome(id) : !naturalBiomes || id < 0
                    || TerralithBiomeClassifier.isOcean(id) || ShoreClassifier.isGravel(id)
                    || TerralithBiomeClassifier.isCaveBiome(id)) outputs.add(holder);
        });
        if (!showcase) outputs.addAll(regionalOverlay.outputsFor(outputs));
        return TerrainDiffusionBiomeSources.locateOutputs(active, this, outputs);
    }
    private volatile net.minecraft.world.level.levelgen.SurfaceRules.RuleSource regionalMapleFloor;
    private Map<Short, Holder<Biome>> biomeIdMap = null;

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup) {
        this(biomeLookup, false);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith) {
        this(biomeLookup, terralith, false);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes) {
        this(biomeLookup, terralith, naturalBiomes, "");
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, false);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase, boolean underground) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, underground, 0);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase, boolean underground, int undergroundScale) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, underground, undergroundScale, false);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase, boolean underground, int undergroundScale, boolean undergroundRivers) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, underground, undergroundScale,
                undergroundRivers, 1);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase, boolean underground, int undergroundScale,
                                       boolean undergroundRivers, int undergroundRiverVersion) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, underground, undergroundScale,
                undergroundRivers, undergroundRiverVersion, 1);
    }

    public TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                       String ecologyShowcase, boolean underground, int undergroundScale,
                                       boolean undergroundRivers, int undergroundRiverVersion, int undergroundProfileVersion) {
        this(biomeLookup, terralith, naturalBiomes, ecologyShowcase, underground, undergroundScale,
                undergroundRivers, undergroundRiverVersion, undergroundProfileVersion, 1, 0);
    }

    private TerrainDiffusionBiomeSource(HolderGetter<Biome> biomeLookup, boolean terralith, boolean naturalBiomes,
                                        String ecologyShowcase, boolean underground, int undergroundScale,
                                        boolean undergroundRivers, int undergroundRiverVersion,
                                        int undergroundProfileVersion, int biomeProfile, int habitatRevision) {
        if (undergroundProfileVersion < 1 || undergroundProfileVersion > 2
                || undergroundRiverVersion < 1 || undergroundRiverVersion > 3)
            throw new IllegalArgumentException("Unsupported underground generation profile");
        if (undergroundProfileVersion == 2 && !underground)
            throw new IllegalArgumentException("Deep profile requires underground terrain");
        if (underground && undergroundRivers && (undergroundRiverVersion == 3) != (undergroundProfileVersion == 2))
            throw new IllegalArgumentException("Underground river V3 requires geology profile V2 and vice versa");
        if (naturalBiomes && !terralith && biomeProfile < 3)
            throw new IllegalArgumentException("Natural profiles 1 and 2 require terralith=true and the compatibility pack");
        if (!ecologyShowcase.isEmpty() && (!naturalBiomes || !EcologyClassifier.BIOMES.contains(ecologyShowcase)))
            throw new IllegalArgumentException("ecology_showcase requires natural_biomes and a known ecology biome");
        this.biomeLookup = biomeLookup;
        if (biomeProfile >= 4 && terralith) throw new IllegalArgumentException("Profiles 4–6 require independent biomes");
        if (biomeProfile >= 3 && !naturalBiomes) throw new IllegalArgumentException("Realism requires natural_biomes");
        if (habitatRevision != 0 && (habitatRevision < 1 || habitatRevision > DRYLAND_HABITAT_REVISION || biomeProfile != 6 || !naturalBiomes
                || terralith || !ecologyShowcase.isEmpty()))
            throw new IllegalArgumentException("habitat_revision must be 0, or 1/2 for an independent, non-showcase profile 6 world");
        this.terralith = terralith;
        this.naturalBiomes = naturalBiomes;
        this.ecologyShowcase = ecologyShowcase;
        this.underground = underground;
        this.undergroundRivers = underground && undergroundRivers;
        this.undergroundRiverVersion = undergroundRiverVersion;
        this.undergroundProfileVersion = undergroundProfileVersion;
        this.biomeProfile = biomeProfile;
        this.habitatRevision = habitatRevision;
        // No tag queries, regional palette, or optional holder creation in an independent world.
        this.regionalOverlay = independentBiomes() ? null : new OptionalBiomeOverlay(biomeLookup, biomeProfile == 3);
        this.undergroundScale = undergroundScale;
        Map<Integer, Holder<Biome>> ecological = new HashMap<>();
        if (naturalBiomes) {
            for (int i = 0; i < EcologyClassifier.BIOMES.size(); i++) {
                ecological.put(i + 1, biomeLookup.getOrThrow(ResourceKey.create(Registries.BIOME,
                        ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "ecology/" + EcologyClassifier.BIOMES.get(i)))));
            }
        }
        this.ecologicalBiomes = Map.copyOf(ecological);
        Map<Short, Holder<Biome>> entries = new HashMap<>();
        if (naturalBiomes) {
            entries.put(ShoreClassifier.BEACH, biomeLookup.getOrThrow(Biomes.BEACH));
            entries.put(ShoreClassifier.SNOWY_BEACH, biomeLookup.getOrThrow(Biomes.SNOWY_BEACH));
            entries.put(ShoreClassifier.STONY_SHORE, biomeLookup.getOrThrow(Biomes.STONY_SHORE));
        }
        if (independentBiomes()) {
            // The beach holder controls spawns and structure tags. Shingle is a block-level material.
            entries.put(ShoreClassifier.SHINGLE, entries.get(ShoreClassifier.BEACH));
            entries.put(ShoreClassifier.FROZEN, biomeLookup.getOrThrow(Biomes.FROZEN_OCEAN));
            entries.put(ShoreClassifier.COLD, biomeLookup.getOrThrow(Biomes.COLD_OCEAN));
            entries.put(ShoreClassifier.TEMPERATE, biomeLookup.getOrThrow(Biomes.OCEAN));
            entries.put(ShoreClassifier.LUKEWARM, biomeLookup.getOrThrow(Biomes.LUKEWARM_OCEAN));
            entries.put(ShoreClassifier.WARM, biomeLookup.getOrThrow(Biomes.WARM_OCEAN));
            entries.put(ShoreClassifier.DEEP_FROZEN, biomeLookup.getOrThrow(Biomes.DEEP_FROZEN_OCEAN));
            entries.put(ShoreClassifier.DEEP_COLD, biomeLookup.getOrThrow(Biomes.DEEP_COLD_OCEAN));
            entries.put(ShoreClassifier.DEEP_TEMPERATE, biomeLookup.getOrThrow(Biomes.DEEP_OCEAN));
            entries.put(ShoreClassifier.DEEP_LUKEWARM, biomeLookup.getOrThrow(Biomes.DEEP_LUKEWARM_OCEAN));
            this.independentCoasts = Map.copyOf(entries);
            this.independentCaves = ecologyShowcase.isEmpty() ? new IndependentCaves(biomeLookup, biomeProfile) : null;
            this.terralithBiomes = Map.of();
            this.caveBiomes = Set.of();
            this.biomeIdMap = Map.of();
            return;
        }
        this.independentCoasts = Map.of();
        this.independentCaves = null;
        if (terralith) {
            // Fail during world loading if the required pack is missing, rather
            // than silently generating a different world in unexplored chunks.
            short id = 1;
            for (String name : TerralithBiomeClassifier.biomeNames()) {
                entries.put(id++, biomeLookup.getOrThrow(ResourceKey.create(Registries.BIOME,
                        ResourceLocation.parse(name))));
            }
        }
        this.terralithBiomes = Map.copyOf(entries);
        this.caveBiomes = entries.entrySet().stream()
                .filter(entry -> TerralithBiomeClassifier.isCaveBiome(entry.getKey()))
                .map(Map.Entry::getValue).collect(Collectors.toUnmodifiableSet());
        requireBiomeIdMap();
    }

    public boolean naturalBiomes() { return naturalBiomes; }
    public final boolean independentBiomes() { return naturalBiomes && biomeProfile >= 3 && !terralith; }
    public boolean hasRegionalModBiomes() {
        return regionalOverlay != null && ecologyShowcase.isEmpty() && regionalOverlay.possible().findAny().isPresent();
    }
    public void bindRegionalSurfaces(net.minecraft.core.RegistryAccess registries) {
        if (regionalOverlay != null) regionalMapleFloor = RegionalSurfaceRules.mapleFloor(registries);
    }
    public net.minecraft.world.level.levelgen.SurfaceRules.RuleSource regionalMapleFloor() { return regionalMapleFloor; }
    public boolean usesDryGrove() { return !naturalBiomes && !terralith && biomeProfile >= 2; }
    public int naturalTerrainProfile() { return naturalBiomes ? biomeProfile : 0; }
    /** A saved-world choice. Absent on all historical presets, including the original profile 6. */
    public int habitatRevision() { return habitatRevision; }
    /** The resolved, synced tag members for diagnostics. Query only after registry binding. */
    public List<String> regionalBiomeIds() {
        if (regionalOverlay == null) return List.of();
        return regionalOverlay.possible().map(h -> h.unwrapKey().orElseThrow().location().toString()).sorted().toList();
    }
    public boolean underground() { return underground; }
    public boolean undergroundRivers() { return undergroundRivers; }
    public int undergroundRiverVersion() { return undergroundRiverVersion; }
    public int undergroundProfileVersion() { return undergroundProfileVersion; }
    public String ecologyShowcase() { return ecologyShowcase; }

    public void bindTerrainFloor(int minY) {
        if (independentBiomes()) boundFloor = minY;
    }

    private Holder<Biome> independentCave(int x, int y, int z, int groundY,
                                           EcologyClassifier.Sample climate, short metres) {
        int scale = underground ? undergroundScale() : WorldScaleManager.getCurrentScale();
        // Creation previews have no server level yet. Use the shipped dimension heights there.
        Integer bound = boundFloor;
        int floor = bound != null ? bound : underground ? Math.max(-1968, -64 - 336 * scale) : -64;
        return independentCaves.select(LocalTerrainProvider.getSeed(), x, y, z, scale, floor, groundY,
                climate.temperature(), climate.moisture(), climate.slope(), metres);
    }

    /** Called on world load, before async generation; the codec preserves this identity. */
    public synchronized void bindUndergroundScale(int scale) {
        if (!underground) return;
        int selected = WorldScaleManager.clampScale(scale);
        if (undergroundScale != 0 && undergroundScale != selected)
            throw new IllegalStateException("Underground world scale is fixed at " + undergroundScale
                    + "; changing saved scale to " + selected + " would split existing terrain");
        undergroundScale = selected;
    }

    public int boundUndergroundScale() {
        if (undergroundScale == 0) throw new IllegalStateException("Underground scale was not bound on world load");
        return undergroundScale;
    }

    private int undergroundScale() {
        // Unbound sources exist in the creation preview, whose terrain also uses this scope.
        return undergroundScale == 0 ? WorldScaleManager.getCurrentScale() : undergroundScale;
    }

    private TerralithBiomeClassifier.CaveRegions caveRegions() {
        long seed = LocalTerrainProvider.getSeed();
        var regions = caveRegions;
        if (regions == null || regions.worldSeed() != seed) {
            regions = TerralithBiomeClassifier.CaveRegions.forSeed(seed);
            caveRegions = regions;
        }
        return regions;
    }

    /** Immutable-source adapter for verified background searches; never fetches another tile. */
    Holder<Biome> fastLocateBiome(int blockX, int blockY, int blockZ, int startX, int startZ,
                                HeightmapData data) {
        if (data == null || data.biomeIds == null)
            throw new IllegalStateException("Exact biome tile unavailable");
        return biomeFromTile(blockX, blockY, blockZ, startX, startZ, data);
    }

    /** Coarse labels are ranking hints only, including in the natural ecology preset. */
    Holder<Biome> fastLocateHint(int x, int z,
            com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate climate,
            CoarseBiomeHints hints) {
        if (naturalBiomes) {
            if (!independentBiomes() && !ecologyShowcase.isEmpty()) return showcaseBiome();
            var v = climate.sample(x, z);
            if (independentBiomes()) {
                float estimate = climate.estimatedElevation(x, z);
                if (estimate < 0) return independentCoasts.get(ShoreClassifier.ocean(estimate,
                        EcologyClassifier.independentTemperature(estimate, v.temperature(), v.precipitation(), v.elevation())));
                var land = EcologyClassifier.select(x, z, estimate, 0, false,
                        v.temperature(), v.precipitation(), v.elevation(), true);
                return locateLandHint(land.sample().biomeId(), x, z);
            }
            var selection = EcologyClassifier.select(x, z, v.elevation(), 0, false,
                    v.temperature(), v.precipitation(), v.elevation());
            if (selection.terrainBiomeId() != 0)
                return regionalOverlay.select(terralithBiomes.get(selection.terrainBiomeId()), x, z);
            int id = selection.sample().biomeId();
            return regionalOverlay.selectLand(ecologicalBiomes.get(id), x, z, id, selection.sample(), v.elevation());
        }
        Holder<Biome> hint = terralith ? terralithBiomes.get(hints.terralithAt(x, z)) : null;
        return regionalOverlay.select(hint != null ? hint : biomeIdMap.get(hints.vanillaAt(x, z)), x, z);
    }

    private Holder<Biome> showcaseBiome() {
        return ecologicalBiomes.get(EcologyClassifier.BIOMES.indexOf(ecologyShowcase) + 1);
    }

    Holder<Biome> locateLandHint(int id, int x, int z) {
        if (independentBiomes()) return ecologyShowcase.isEmpty() ? ecologicalBiomes.get(id) : showcaseBiome();
        return regionalOverlay.selectLand(ecologyShowcase.isEmpty() ? ecologicalBiomes.get(id) : showcaseBiome(),
                x, z, id, null, 0);
    }

    Holder<Biome> locateMarineHint(short id, float temperature) {
        if (independentBiomes()) return independentCoasts.get(id);
        if (id != 0) return terralithBiomes.get(id);
        // Broad temperature approximates the vanilla classifier's perturbed local climate.
        return biomeIdMap.get((short)(temperature < -5 ? 48 : temperature < 5 ? 46 : temperature < 20 ? 44 : 41));
    }

    Holder<Biome> locateFrozenOcean() { return biomeLookup.getOrThrow(Biomes.FROZEN_OCEAN); }

    Holder<Biome> locateCaveHint(int x, int y, int z, int surfaceY, EcologyClassifier.Sample climate, short metres) {
        if (independentBiomes()) return independentCaves == null ? null
                : independentCave(x, y, z, surfaceY - 1, climate, metres);
        return terralithBiomes.get(SEEDED_CAVE_REGIONS
                ? TerralithBiomeClassifier.selectCave(x, y, z, surfaceY, (short)0, underground, undergroundScale(), caveRegions())
                : TerralithBiomeClassifier.selectCave(x, y, z, surfaceY, (short)0, underground, undergroundScale()));
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    private void requireBiomeIdMap() {
        if (biomeIdMap == null) {
            biomeIdMap = Map.ofEntries(
                    entry((short) 1, this.biomeLookup.getOrThrow(Biomes.PLAINS)),
                    entry((short) 3, this.biomeLookup.getOrThrow(Biomes.SNOWY_PLAINS)),
                    entry((short) 5, this.biomeLookup.getOrThrow(Biomes.DESERT)),
                    entry((short) 6, this.biomeLookup.getOrThrow(Biomes.SWAMP)),
                    entry((short) 8, this.biomeLookup.getOrThrow(Biomes.FOREST)),
                    entry((short) 15, this.biomeLookup.getOrThrow(Biomes.TAIGA)),
                    entry((short) 16, this.biomeLookup.getOrThrow(Biomes.SNOWY_TAIGA)),
                    entry((short) 17, this.biomeLookup.getOrThrow(Biomes.SAVANNA)),
                    entry((short) 19, this.biomeLookup.getOrThrow(Biomes.WINDSWEPT_HILLS)),
                    entry((short) 23, this.biomeLookup.getOrThrow(Biomes.JUNGLE)),
                    entry((short) 26, this.biomeLookup.getOrThrow(Biomes.BADLANDS)),
                    entry((short) 29, this.biomeLookup.getOrThrow(Biomes.MEADOW)),
                    entry((short) 31, this.biomeLookup.getOrThrow(biomeProfile >= 2 ? DRY_GROVE : Biomes.GROVE)),
                    entry((short) 32, this.biomeLookup.getOrThrow(Biomes.SNOWY_SLOPES)),
                    entry((short) 33, this.biomeLookup.getOrThrow(Biomes.FROZEN_PEAKS)),
                    entry((short) 35, this.biomeLookup.getOrThrow(Biomes.STONY_PEAKS)),
                    entry((short) 41, this.biomeLookup.getOrThrow(Biomes.WARM_OCEAN)),
                    entry((short) 44, this.biomeLookup.getOrThrow(Biomes.OCEAN)),
                    entry((short) 46, this.biomeLookup.getOrThrow(Biomes.COLD_OCEAN)),
                    entry((short) 48, this.biomeLookup.getOrThrow(Biomes.FROZEN_OCEAN)),
                    entry((short) 108, this.biomeLookup.getOrThrow(FOREST_SPARSE)),
                    entry((short) 115, this.biomeLookup.getOrThrow(TAIGA_SPARSE)),
                    entry((short) 116, this.biomeLookup.getOrThrow(SNOWY_TAIGA_SPARSE))
            );
        }
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        if (independentBiomes()) {
            Stream<Holder<Biome>> land = ecologyShowcase.isEmpty() ? ecologicalBiomes.values().stream()
                    : Stream.of(showcaseBiome());
            Stream<Holder<Biome>> caves = independentCaves == null ? Stream.empty() : independentCaves.possible();
            return Stream.concat(Stream.concat(land, independentCoasts.values().stream()), caves).distinct()
                    .sorted(java.util.Comparator.comparing(h -> h.unwrapKey().orElseThrow().location().toString()));
        }
        if (!ecologyShowcase.isEmpty()) return Stream.concat(
                Stream.concat(Stream.of(showcaseBiome()), biomeIdMap.entrySet().stream()
                        .filter(entry -> EcologyShowcaseProfile.isVanillaOcean(entry.getKey())).map(Map.Entry::getValue)),
                terralithBiomes.entrySet().stream()
                        .filter(entry -> EcologyShowcaseProfile.retainsTerrainBiome(entry.getKey()))
                        .map(Map.Entry::getValue)).distinct();
        requireBiomeIdMap();
        return Stream.concat(Stream.concat(biomeIdMap.values().stream(), terralithBiomes.values().stream()),
                Stream.concat(ecologicalBiomes.values().stream(), regionalOverlay.possible())).distinct();
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler noise) {
        requireBiomeIdMap();

        // x, y, z are in quart coordinates (block / 4)
        int blockX = QuartPos.toBlock(x);
        int blockZ = QuartPos.toBlock(z);

        int tileSize = LocalTerrainProvider.sampleTileSize();
        int tileShift = Integer.numberOfTrailingZeros(tileSize);

        int tileX = blockX >> tileShift;
        int tileZ = blockZ >> tileShift;

        int blockStartX = tileX << tileShift;
        int blockStartZ = tileZ << tileShift;
        int blockEndX = blockStartX + tileSize;
        int blockEndZ = blockStartZ + tileSize;

        HeightmapData data = LocalTerrainProvider.getInstance().fetchBiomeHeightmap(blockStartZ, blockStartX, blockEndZ, blockEndX);
        return biomeFromTile(blockX, QuartPos.toBlock(y), blockZ, blockStartX, blockStartZ, data);
    }

    private Holder<Biome> biomeFromTile(int blockX, int blockY, int blockZ,
                                        int blockStartX, int blockStartZ, HeightmapData data) {
        if (independentBiomes() && (data == null || data.ecology == null || data.biomeIds == null))
            throw new IllegalStateException("Missing independent biome tile");
        if (data != null && data.biomeIds != null) {
            int localX = Math.max(0, Math.min(data.width  - 1, blockX - blockStartX));
            int localZ = Math.max(0, Math.min(data.height - 1, blockZ - blockStartZ));
            if (independentBiomes()) {
                short metres = data.heightmap[localZ][localX];
                int groundY = terrainBoundaryY(metres) - 1;
                if (independentCaves != null && blockY < groundY) {
                    var cave = independentCave(blockX, blockY, blockZ, groundY, data.ecology.sample(localX, localZ), metres);
                    if (cave != null) return cave;
                }
                short terrain = data.ecology.terrainBiomeId(localX, localZ);
                var surface = terrain != 0 ? independentCoasts.get(terrain)
                        : ecologyShowcase.isEmpty() ? ecologicalBiomes.get(data.ecology.biomeId(localX, localZ)) : showcaseBiome();
                if (surface == null) throw new IllegalStateException("Invalid independent terrain label " + terrain);
                return surface;
            }
            if (terralith && data.terralithBiomeIds != null) {
                if (naturalBiomes && data.ecology == null) throw new IllegalStateException("Natural ecology data missing");
                short surfaceId = naturalBiomes ? data.ecology.terrainBiomeId(localX, localZ)
                        : data.terralithBiomeIds[localZ][localX];
                if (!ecologyShowcase.isEmpty()) {
                    if (EcologyShowcaseProfile.retainsTerrainBiome(surfaceId)) {
                        Holder<Biome> marine = terralithBiomes.get(surfaceId);
                        if (marine == null) throw new IllegalStateException("Missing showcase marine biome: " + surfaceId);
                        return marine;
                    }
                    short vanillaId = data.biomeIds[localZ][localX];
                    if (EcologyShowcaseProfile.isVanillaOcean(vanillaId)) return biomeIdMap.get(vanillaId);
                    return showcaseBiome();
                }
                int surfaceY = terrainBoundaryY(data.heightmap[localZ][localX]);
                short caveId = SEEDED_CAVE_REGIONS
                        ? TerralithBiomeClassifier.selectCave(blockX, blockY, blockZ,
                                surfaceY, surfaceId, underground, undergroundScale(), caveRegions())
                        : TerralithBiomeClassifier.selectCave(blockX, blockY, blockZ,
                                surfaceY, surfaceId, underground, undergroundScale());
                if (naturalBiomes && caveId == 0) {
                    int id = data.ecology.biomeId(localX, localZ);
                    Holder<Biome> ecological = ecologicalBiomes.get(id);
                    if (ecological != null) return regionalOverlay.selectLand(ecological, blockX, blockZ, id,
                            biomeProfile >= 3 ? data.ecology.sample(localX, localZ) : null,
                            data.heightmap[localZ][localX]);
                }
                Holder<Biome> selected = terralithBiomes.get(caveId == 0 ? surfaceId : caveId);
                if (selected != null) return caveId == 0 ? regionalOverlay.select(selected, blockX, blockZ) : selected;
            }
            Holder<Biome> entry = biomeIdMap.get(data.biomeIds[localZ][localX]);
            if (entry != null) return regionalOverlay.select(entry, blockX, blockZ);
        }

        return biomeIdMap.get((short) 1);
    }

    /** Exclusive solid terrain boundary, using this world's saved vertical profile. */
    public int terrainBoundaryY(short meters) {
        return underground ? HeightConverter.convertToMinecraftHeight(meters, undergroundScale(), undergroundProfileVersion)
                : HeightConverter.convertToMinecraftHeight(meters);
    }

    /** Exact /locate biome traversal with request-local reuse of consecutive tile reads. */
    @Override
    public Pair<BlockPos, Holder<Biome>> findClosestBiome3d(BlockPos pos, int radius,
            int horizontalStep, int verticalStep, Predicate<Holder<Biome>> biomePredicate,
            Climate.Sampler sampler, LevelReader level) {
        // A subclass may override getNoiseBiome; preserve its virtual dispatch.
        if (getClass() != TerrainDiffusionBiomeSource.class
                || "false".equalsIgnoreCase(System.getProperty("td.locate.biomeCache")))
            return super.findClosestBiome3d(pos, radius, horizontalStep, verticalStep,
                    biomePredicate, sampler, level);
        Set<Holder<Biome>> accepted = possibleBiomes().stream().filter(biomePredicate)
                .collect(Collectors.toUnmodifiableSet());
        if (accepted.isEmpty()) return null;
        Predicate<Holder<Biome>> matches = accepted::contains;
        int steps = Math.floorDiv(radius, horizontalStep);
        int[] heights = Mth.outFromOrigin(pos.getY(), level.getMinBuildHeight() + 1,
                level.getMaxBuildHeight(), verticalStep).toArray();
        // Only these two modes return before all Y-dependent cave selection in biomeFromTile.
        boolean verticallyInvariant = !terralith && independentCaves == null || !ecologyShowcase.isEmpty();
        ExactBiomeSearch<HeightmapData, Holder<Biome>> search = new ExactBiomeSearch<>(
                LocalTerrainProvider.sampleTileSize(),
                (x, z, size) -> LocalTerrainProvider.getInstance()
                        .fetchBiomeHeightmap(z, x, z + size, x + size),
                this::biomeFromTile, verticallyInvariant);
        // Keep Minecraft's own spiral and vertical sequence: first-hit/tie order is unchanged.
        for (BlockPos.MutableBlockPos offset : BlockPos.spiralAround(BlockPos.ZERO, steps,
                Direction.EAST, Direction.SOUTH)) {
            int x = pos.getX() + offset.getX() * horizontalStep;
            int z = pos.getZ() + offset.getZ() * horizontalStep;
            ExactBiomeSearch.Match<Holder<Biome>> match = search.findColumn(x, z, heights, matches);
            if (match != null) return Pair.of(new BlockPos(x, match.blockY(), z), match.biome());
        }
        return null;
    }

    /** Called only by concentric-ring placement; separate from the command search above. */
    public Pair<BlockPos, Holder<Biome>> findRingBiome(int x, int y, int z, int radius,
                                                     Predicate<Holder<Biome>> preferred, RandomSource random) {
        requireBiomeIdMap();
        if (collectPossibleBiomes().noneMatch(preferred)) return null;
        int tileSize = TerrainDiffusionConfig.tileSize();
        int scale = WorldScaleManager.getCurrentScale();
        List<RingBiomeSearch.Tile> tiles = RingBiomeSearch.tiles(x, z, radius, tileSize);
        if (ringSearchStarted.compareAndSet(false, true)) {
            LOG.info("Preparing structure ring positions with coarse-ranked terrain tiles (tile size {})", tileSize);
        }
        int qr = radius / 4;
        int minX = (Math.floorDiv(x, 4) - qr) * 4, maxX = (Math.floorDiv(x, 4) + qr) * 4;
        int minZ = (Math.floorDiv(z, 4) - qr) * 4, maxZ = (Math.floorDiv(z, 4) + qr) * 4;
        CoarseBiomeHints hints;
        com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate broad;
        try {
            broad = independentBiomes() ? LocalTerrainProvider.getBroadEcologyClimate(minX, minZ, maxX + 1, maxZ + 1, scale) : null;
            hints = independentBiomes() ? null : LocalTerrainProvider.getCoarseBiomeHints(minX, minZ, maxX, maxZ, scale);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during structure biome search", e);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to prepare structure biome hints", e);
        }
        LocalTerrainProvider provider = LocalTerrainProvider.getInstance();
        int blockY = QuartPos.toBlock(QuartPos.fromBlock(y));
        RingBiomeSearch.Result<Holder<Biome>> result = RingBiomeSearch.find(tiles, tile -> {
            // Count approximate matches over the tile's search portion, not just its center.
            int score = 0;
            for (int qz : new int[]{tile.minQuartZ(), (tile.minQuartZ() + tile.maxQuartZ()) >> 1, tile.maxQuartZ()}) {
                for (int qx : new int[]{tile.minQuartX(), (tile.minQuartX() + tile.maxQuartX()) >> 1, tile.maxQuartX()}) {
                    Holder<Biome> predicted = independentBiomes() ? fastLocateHint(qx * 4, qz * 4, broad, null)
                            : terralith ? terralithBiomes.get(hints.terralithAt(qx * 4, qz * 4)) : null;
                    if (predicted == null) predicted = biomeIdMap.get(hints.vanillaAt(qx * 4, qz * 4));
                    if (predicted != null && preferred.test(predicted)) score++;
                }
            }
            return score;
        }, tile -> {
            // The closure retains this exact tile through the whole scan, even if the
            // shared LRU cache is evicted by other concurrent structure searches.
            HeightmapData data = provider.fetchHeightmap(tile.blockZ(), tile.blockX(),
                    tile.blockZ() + tileSize, tile.blockX() + tileSize);
            return (bx, bz) -> biomeFromTile(bx, blockY, bz, tile.blockX(), tile.blockZ(), data);
        }, preferred, random::nextInt);
        int totalTiles = searchedRingTiles.addAndGet(result.loadedTiles());
        int finished = completedRingSearches.incrementAndGet();
        if (finished % 16 == 0) LOG.info("Structure biome searches: {} complete, {} detailed tile reads", finished, totalTiles);
        LOG.debug("Structure biome search at ({}, {}): {} tiles, {} samples, preferred biome found={}",
                x, z, result.loadedTiles(), result.testedSamples(), result.biome() != null);
        return result.biome() == null ? null : Pair.of(new BlockPos(result.blockX(), y, result.blockZ()), result.biome());
    }
}
