package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Observe a naturally generated start and vanilla's map lookup at the same grid site. */
final class NativeStructureSpacingObservation {
    private NativeStructureSpacingObservation() {}

    private static JsonArray position(ChunkPos pos) {
        JsonArray pair = new JsonArray();
        pair.add(pos.x);
        pair.add(pos.z);
        return pair;
    }

    static String run(ServerLevel level, String site) {
        String[] fields = site.split("@", -1);
        String[] coordinates = fields[1].split(",", -1);
        var target = new ChunkPos(Integer.parseInt(coordinates[0]), Integer.parseInt(coordinates[1]));
        var id = ResourceLocation.parse(fields[0]);
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var member = registry.getHolderOrThrow(ResourceKey.create(Registries.STRUCTURE, id));
        var tag = TagKey.create(Registries.STRUCTURE_SET, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "scale_spacing"));
        var sets = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).holders()
                .filter(holder -> holder.is(tag) && holder.value().structures().stream().anyMatch(entry -> entry.structure().equals(member))).toList();
        var state = level.getChunkSource().getGeneratorState();
        var current = state.possibleStructureSets().stream().map(holder -> holder.value())
                .filter(set -> set.structures().stream().anyMatch(entry -> entry.structure().equals(member)))
                .map(set -> set.placement()).filter(RandomSpreadStructurePlacement.class::isInstance)
                .map(RandomSpreadStructurePlacement.class::cast).toList();
        if (sets.size() != 1 || current.size() != 1 || !(sets.getFirst().value().placement() instanceof RandomSpreadStructurePlacement original)) {
            throw new IllegalStateException("Expected a single registered and active random-spread set for " + id);
        }
        var active = current.getFirst();
        var lookups = state.getPlacementsForStructure(member);
        var levelChunk = level.getChunk(target.x, target.z, ChunkStatus.FULL, true);
        var start = levelChunk.getStartForStructure(member.value());
        var hit = level.getChunkSource().getGenerator().findNearestMapStructure(level, HolderSet.direct(member),
                new BlockPos(target.getMiddleBlockX(), 80, target.getMiddleBlockZ()), 0, false);
        var report = new JsonObject();
        report.addProperty("event", "structure_spacing_observation");
        report.addProperty("phase", "after_native_water_settlement");
        report.addProperty("seed", level.getSeed());
        report.addProperty("structure", id.toString());
        report.add("target", position(target));
        report.addProperty("registeredSpacing", original.spacing());
        report.addProperty("registeredSeparation", original.separation());
        report.addProperty("activeSpacing", active.spacing());
        report.addProperty("activeSeparation", active.separation());
        var registeredOwner = original.getPotentialStructureChunk(state.getLevelSeed(), target.x, target.z);
        var activeOwner = active.getPotentialStructureChunk(state.getLevelSeed(), target.x, target.z);
        report.add("registeredOwner", position(registeredOwner));
        report.add("activeOwner", position(activeOwner));
        report.addProperty("bothLocatePlacementsRegistered", lookups.contains(original) && lookups.contains(active));
        boolean valid = start != null && start.isValid() && start.getChunkPos().equals(target);
        report.addProperty("validStart", valid);
        if (valid) {
            var raw = new ByteArrayOutputStream();
            try (var output = new DataOutputStream(raw)) {
                NbtIo.write(start.createTag(StructurePieceSerializationContext.fromLevel(level), target), output);
                report.addProperty("startNbtSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())));
            } catch (java.io.IOException | java.security.NoSuchAlgorithmException error) {
                throw new IllegalStateException("Could not serialize the natural structure start at " + target, error);
            }
            report.addProperty("pieces", start.getPieces().size());
        }
        boolean located = hit != null && member.equals(hit.getSecond()) && target.equals(new ChunkPos(hit.getFirst()));
        report.addProperty("exactNativeLocate", located);
        if (hit != null) report.add("locatedOwner", position(new ChunkPos(hit.getFirst())));
        report.addProperty("status", valid && located && !registeredOwner.equals(target) && activeOwner.equals(target)
                && lookups.contains(original) && lookups.contains(active) ? "passed" : "not_observed");
        return report.toString();
    }
}
