package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exercise the real codec against the running server registry, without requesting terrain. */
final class HabitatCodecAudit {
    private static JsonObject settings(int profile) {
        var json = new JsonObject();
        if (profile > 1) json.addProperty("biome_profile", profile);
        if (profile >= 3) json.addProperty("natural_biomes", true);
        return json;
    }

    static Map<String,Object> check(HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var codec = TerrainDiffusionBiomeSource.CODEC.codec();
        var tested = new ArrayList<Integer>();
        for (int p = 1; p <= 6; p++) {
            var raw = settings(p);
            var original = codec.parse(ops, raw).getOrThrow();
            var saved = codec.encodeStart(ops, original).getOrThrow();
            raw.addProperty("habitat_revision", 0);
            var zero = codec.parse(ops, raw).getOrThrow();
            var reopened = codec.parse(ops, saved).getOrThrow();
            if (original.habitatRevision() != 0 || reopened.habitatRevision() != 0
                    || zero.habitatRevision() != 0 || saved.getAsJsonObject().has("habitat_revision")
                    || !saved.equals(codec.encodeStart(ops, zero).getOrThrow())
                    || !saved.equals(codec.encodeStart(ops, reopened).getOrThrow())
                    || !original.possibleBiomes().equals(zero.possibleBiomes()))
                throw new IllegalStateException("Incompatible baseline biome profile " + p);
            tested.add(p);
        }
        var trials = new ArrayList<Integer>();
        var invalid = new ArrayList<JsonObject>();
        var baseline = codec.parse(ops, settings(6)).getOrThrow();
        for (int revision : List.of(1, 2)) {
            var trial = settings(6);
            trial.addProperty("habitat_revision", revision);
            var source = codec.parse(ops, trial).getOrThrow();
            var saved = codec.encodeStart(ops, source).getOrThrow();
            var reopened = codec.parse(ops, saved).getOrThrow();
            if (reopened.habitatRevision() != revision || reopened.naturalTerrainProfile() != 6
                    || !reopened.independentBiomes() || !baseline.possibleBiomes().equals(reopened.possibleBiomes())
                    || !saved.equals(codec.encodeStart(ops, reopened).getOrThrow()))
                throw new IllegalStateException("Habitat selection was not preserved: " + revision);
            trials.add(reopened.habitatRevision());
            var older = settings(5);
            older.addProperty("habitat_revision", revision);
            var demo = trial.deepCopy();
            demo.addProperty("ecology_showcase", "desert");
            var mixed = trial.deepCopy();
            mixed.addProperty("terralith", true);
            invalid.addAll(List.of(older, demo, mixed));
        }
        for (int revision : List.of(-1, 3)) {
            var outOfRange = settings(6);
            outOfRange.addProperty("habitat_revision", revision);
            invalid.add(outOfRange);
        }
        int rejected = 0;
        for (var input : invalid) {
            try {
                if (codec.parse(ops, input).error().isPresent()) rejected++;
            } catch (IllegalArgumentException badProfile) {
                rejected++;
            }
        }
        if (rejected != invalid.size()) throw new IllegalStateException("An invalid habitat profile was accepted");
        return Map.of("legacyRoundTrips", tested, "trialRoundTrips", trials,
                "rejected", rejected);
    }
}
