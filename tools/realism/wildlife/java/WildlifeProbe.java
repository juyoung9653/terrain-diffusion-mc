package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.ecology.WildlifeHabitat;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** Tests the actual spawn-rule dispatch on generated ground. No entities are inserted. */
@EventBusSubscriber(modid = "terrain_diffusion_mc", bus = EventBusSubscriber.Bus.GAME)
public final class WildlifeProbe {
    private static final String REQUEST = System.getProperty("td.wildlifeAudit");
    private record Attempt(int x, int y, int z, String biome, String ground, String animal,
                           boolean vanilla, boolean event, boolean habitat, boolean natural, boolean generation) {}
    private static final class Counts {
        int allowed, vetoed;
        boolean complete() { return allowed > 0 && vetoed > 0; }
    }

    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if (REQUEST != null && event.getLevel() instanceof ServerLevel level)
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, level.getServer());
    }

    @SubscribeEvent public static void start(ServerStartedEvent event) throws Exception {
        if (REQUEST == null) return;
        var server = event.getServer();
        var level = server.overworld();
        var report = new LinkedHashMap<String, Object>();
        var rows = new ArrayList<Attempt>();
        var totals = new LinkedHashMap<String, Counts>();
        var animals = new EntityType<?>[]{EntityType.WOLF, EntityType.COW};
        for (var type : animals) totals.put(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString(), new Counts());
        report.put("request", REQUEST);
        report.put("seed", level.getSeed());
        report.put("scale", WorldScaleManager.getCurrentScale());
        report.put("profile", WorldScaleManager.naturalTerrainProfile());
        report.put("attempts", rows);
        report.put("bySpecies", totals);
        try {
            if (!Realism.enabled(level)) throw new AssertionError("Expected profile 3");
            // Start at the native village support chunk, then its immediate neighbourhood.
            scan: for (int radius = 0; radius <= 2; radius++) {
                for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int cx = 157 + dx, cz = 37 + dz;
                    level.getChunk(cx, cz);
                    for (int i = 0; i < 256; i++) {
                        int x = cx * 16 + i % 16, z = cz * 16 + i / 16;
                        var pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                        String biome = level.getBiome(pos).unwrapKey().orElseThrow().location().toString();
                        if (!biome.startsWith("terrain-diffusion-mc:ecology/")) continue;
                        for (var type : animals) {
                            String animal = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
                            Counts counts = totals.get(animal);
                            if (counts.complete()) continue;
                            long seed = pos.asLong() ^ level.getSeed();
                            boolean vanilla = type == EntityType.WOLF
                                    ? Wolf.checkWolfSpawnRules(EntityType.WOLF, level, MobSpawnType.NATURAL, pos, RandomSource.create(seed))
                                    : Animal.checkAnimalSpawnRules(EntityType.COW, level, MobSpawnType.NATURAL, pos, RandomSource.create(seed));
                            if (!vanilla || !SpawnPlacements.isSpawnPositionOk(type, level, pos)) continue;
                            boolean control = SpawnPlacements.checkSpawnRules(type, level, MobSpawnType.EVENT, pos, RandomSource.create(seed));
                            boolean habitat = WildlifeHabitat.allows(type, level, pos);
                            boolean natural = SpawnPlacements.checkSpawnRules(type, level, MobSpawnType.NATURAL, pos, RandomSource.create(seed));
                            boolean generation = SpawnPlacements.checkSpawnRules(type, level, MobSpawnType.CHUNK_GENERATION, pos, RandomSource.create(seed));
                            rows.add(new Attempt(x, pos.getY(), z, biome,
                                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos.below()).getBlock()).toString(),
                                    animal, vanilla, control, habitat, natural, generation));
                            if (!control || natural != habitat || generation != habitat)
                                throw new AssertionError("Spawn dispatch mismatch at " + pos);
                            if (habitat) counts.allowed++; else counts.vetoed++;
                            if (totals.values().stream().allMatch(Counts::complete)) break scan;
                        }
                    }
                }
            }
            report.put("success", totals.values().stream().allMatch(Counts::complete));
        } catch (Throwable failure) {
            report.put("success", false);
            report.put("failure", failure.toString());
            failure.printStackTrace();
        } finally {
            try {
                Files.writeString(server.getWorldPath(LevelResource.ROOT).resolve("wildlife.json"),
                        new GsonBuilder().setPrettyPrinting().create().toJson(report), StandardOpenOption.CREATE_NEW);
            } finally {
                server.halt(false);
            }
        }
    }
}
