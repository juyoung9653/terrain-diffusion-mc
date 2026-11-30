package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

import java.util.List;

/** Run against the loaded 1.21.1 registries of a fresh, unmodified-weather fixture. */
public final class TerrainBiomeProfileAudit {
    private TerrainBiomeProfileAudit() {}

    public static String run(HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var codec = TerrainDiffusionBiomeSource.CODEC.codec();
        var settings = new JsonObject();
        var legacy = codec.parse(ops, settings).getOrThrow();
        settings.addProperty("biome_profile", 2);
        var modern = codec.parse(ops, settings).getOrThrow();
        var saved = codec.encodeStart(ops, modern).getOrThrow();
        var reopened = codec.parse(ops, saved).getOrThrow();
        var tile = new HeightmapData(new short[][]{{0}}, new short[][]{{31}}, 1, 1);
        Holder<Biome> vanilla = legacy.fastLocateBiome(0, 63, 0, 0, 0, tile);
        Holder<Biome> grove = modern.fastLocateBiome(0, 63, 0, 0, 0, tile);
        String vanillaId = vanilla.unwrapKey().orElseThrow().location().toString();
        String dryId = grove.unwrapKey().orElseThrow().location().toString();
        BlockPos pos = new BlockPos(0, 63, 0);
        if (!vanillaId.equals("minecraft:grove") || !dryId.equals("terrain-diffusion-mc:dry_grove")
                || !reopened.fastLocateBiome(0, 63, 0, 0, 0, tile).is(grove.unwrapKey().orElseThrow())
                || vanilla.value().getBaseTemperature() != -.2f || grove.value().getBaseTemperature() != 2f
                || vanilla.value().getPrecipitationAt(pos) != Biome.Precipitation.SNOW
                || grove.value().getPrecipitationAt(pos) != Biome.Precipitation.NONE) {
            throw new IllegalStateException("Unexpected grove biome mapping, climate or saved profile");
        }
        for (String id : List.of("is_overworld", "is_forest", "has_structure/pillager_outpost",
                "has_structure/trial_chambers", "stronghold_biased_to", "spawns_cold_variant_frogs",
                "spawns_snow_foxes", "spawns_white_rabbits")) {
            var tag = TagKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace(id));
            if (!vanilla.is(tag) || !grove.is(tag)) throw new IllegalStateException("Missing grove tag " + id);
        }
        var report = new JsonObject();
        report.addProperty("event", "grove_profile_audit");
        report.addProperty("status", "passed");
        report.addProperty("legacyId31", vanillaId);
        report.addProperty("newId31", dryId);
        report.addProperty("savedProfile", saved.getAsJsonObject().get("biome_profile").getAsInt());
        report.addProperty("vanillaPrecipitation", vanilla.value().getPrecipitationAt(pos).getSerializedName());
        report.addProperty("tdPrecipitation", grove.value().getPrecipitationAt(pos).getSerializedName());
        return report.toString();
    }
}
