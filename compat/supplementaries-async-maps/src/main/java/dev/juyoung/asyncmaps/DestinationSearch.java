package dev.juyoung.asyncmaps;

import com.mojang.logging.LogUtils;
import dev.juyoung.asyncmaps.mixin.ChunkFutureAccess;
import dev.juyoung.asyncmaps.mixin.RingAccess;
import net.mehvahdjukaar.moonlight.api.util.math.CircularGridUtils;
import net.mehvahdjukaar.moonlight.api.util.math.Vec2i;
import net.mehvahdjukaar.supplementaries.common.worldgen.FairRingIterator;
import net.mehvahdjukaar.supplementaries.reg.ModTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Server-owned, resumable version of the Supplementaries 4.1.1 destination search. */
final class DestinationSearch {
    private static final Logger LOG = LogUtils.getLogger();
    private static final TicketType<Long> TICKET = TicketType.create("adventure-map", Comparator.<Long>naturalOrder());
    private static final int DISTANCE = 33 - ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);
    private static long sequence;
    final AbstractVillager owner;
    private final ServerLevel level;
    private final BlockPos origin;
    private final CompoundTag request;
    private final TreeMap<Integer, List<Target>> spread = new TreeMap<>();
    private final ArrayDeque<Target> concentric = new ArrayDeque<>();
    private final ArrayDeque<Candidate> candidates = new ArrayDeque<>();
    private final FairRingIterator rings;
    private Iterator<Vec2i> offsets = Collections.emptyIterator();
    private FairRingIterator.Ring ring;
    private Candidate active;
    private Candidate best;
    private StructureStart start;
    private CompletableFuture<ChunkResult<ChunkAccess>> chunk;
    private MapPreview preview;
    private CompletableFuture<Void> samples;
    private int requests;
    private int skipped;
    private int waitingTicks;

    private record Target(Holder<Structure> structure, StructurePlacement placement) {}
    private record Candidate(Target target, ChunkPos pos, long id) {
        BlockPos locate() { return target.placement.getLocatePos(pos); }
    }

    DestinationSearch(AbstractVillager owner, ServerLevel level, CompoundTag request) {
        this.owner = owner;
        this.level = level;
        this.request = request;
        this.origin = BlockPos.of(request.getLong("origin"));
        int radius = request.getInt("radius");
        int limit = request.getInt("limit");
        var structures = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getTag(ModTags.ADVENTURE_MAP_DESTINATIONS).orElseThrow();
        var choices = new ArrayList<>(structures.stream().toList());
        Collections.shuffle(choices);
        var state = level.getChunkSource().getGeneratorState();
        for (var structure : choices.subList(0, Math.min(choices.size(), limit))) {
            for (var placement : state.getPlacementsForStructure(structure)) {
                var target = new Target(structure, placement);
                if (placement instanceof RandomSpreadStructurePlacement p)
                    spread.computeIfAbsent(p.spacing(), ignored -> new ArrayList<>()).add(target);
                else if (placement instanceof ConcentricRingsStructurePlacement) concentric.add(target);
            }
        }
        rings = new FairRingIterator(new ArrayList<>(spread.keySet()), radius, true);
        LOG.debug("Adventure map {} start origin={} radius={} limit={} choices={} spacing={} concentric={}",
                owner.getUUID(), origin, radius, limit, choices.stream().limit(limit)
                        .map(holder -> holder.getRegisteredName()).toList(), spread.keySet(), concentric.size());
    }

    /** Null means pending. Empty means the listing has no result. */
    ItemStack step(Executor previews) {
        if (samples != null) {
            if (!samples.isDone()) return waiting("preview");
            samples.getNow(null);
            synchronized (start) {
                if (!usable(start)) return ItemStack.EMPTY;
                ItemStack map = preview.create(level, best.locate(), best.target.structure);
                if (!map.isEmpty() && request.getBoolean("unexplored")) level.structureManager().addReference(start);
                LOG.debug("Adventure map {} completed target={} position={} empty={} requests={} skipped={}",
                        owner.getUUID(), best.target.structure.getRegisteredName(), best.locate(), map.isEmpty(), requests, skipped);
                return map;
            }
        }
        if (active != null) {
            ChunkResult<ChunkAccess> result = chunk.getNow(null);
            if (result == null) return waiting("chunk");
            var access = result.orElseThrow(() -> new IllegalStateException("Adventure map chunk: " + result.getError()));
            var found = access.getStartForStructure(active.target.structure.value());
            LOG.debug("Adventure map {} received #{} chunk={} status={} target={} valid={} available={} waitedTicks={}",
                    owner.getUUID(), requests, active.pos, access.getPersistedStatus(), active.target.structure.getRegisteredName(),
                    found != null && found.isValid(), usable(found), waitingTicks);
            if (usable(found)
                    && (best == null || closer(active, best))) {
                release(best);
                best = active;
                start = found;
            } else release(active);
            active = null;
            chunk = null;
            waitingTicks = 0;
        }
        // A low-frequency placement (notably mineshafts) can reject hundreds of
        // grid cells. Bound the cheap checks and admit at most one chunk per tick.
        for (int i = 0; i < 64; i++) {
            ItemStack result = advance(previews);
            if (result != null || active != null || samples != null || waitingTicks != 0) return result;
        }
        return null;
    }

    private ItemStack advance(Executor previews) {
        if (candidates.isEmpty()) {
            if (!concentric.isEmpty()) {
                Target target = concentric.getFirst();
                var state = (RingAccess) level.getChunkSource().getGeneratorState();
                var positions = state.asyncMaps$rings().get((ConcentricRingsStructurePlacement) target.placement);
                if (positions != null && !positions.isDone()) return waiting("rings");
                waitingTicks = 0;
                concentric.removeFirst();
                if (positions != null) positions.getNow(List.of()).stream()
                        .sorted(Comparator.comparingDouble(pos -> pos.getMiddleBlockPosition(32).distSqr(origin)))
                        .forEach(pos -> candidates.add(new Candidate(target, pos, ++sequence)));
                return null;
            }
            if (!offsets.hasNext()) {
                if (!rings.hasNext()) return finish(previews);
                var next = rings.next();
                if (best != null && (ring == null || next.commonIterationsIndex() != ring.commonIterationsIndex()))
                    return finish(previews);
                ring = next;
                offsets = CircularGridUtils.iterateInRing(0, 0, ring.radius(), ring.gridSize());
            } else if (best != null && ring.radius() * 16 > 2000) return finish(previews);
            if (!offsets.hasNext()) return null;
            Vec2i offset = offsets.next();
            for (Target target : spread.get(ring.gridSize())) {
                var p = (RandomSpreadStructurePlacement) target.placement;
                var pos = p.getPotentialStructureChunk(level.getSeed(), (origin.getX() >> 4) + offset.x(),
                        (origin.getZ() >> 4) + offset.y());
                candidates.add(new Candidate(target, pos, ++sequence));
            }
        }
        var next = candidates.removeFirst();
        if (best != null && !closer(next, best)) return null;
        // StructureCheck.checkStart uses this exact frequency test for unknown
        // starts. It depends only on seed, salt and candidate chunk coordinates.
        if (!next.target.placement.applyAdditionalChunkRestrictions(next.pos.x, next.pos.z, level.getSeed())) {
            skipped++;
            return null;
        }
        // Query the real structure start, never a predicted location. No speculative
        // structure check that can synchronously scan region files or sample terrain.
        active = next;
        requests++;
        LOG.debug("Adventure map {} request #{} chunk={} target={} skipped={}", owner.getUUID(), requests,
                active.pos, active.target.structure.getRegisteredName(), skipped);
        var source = level.getChunkSource();
        source.addRegionTicket(TICKET, active.pos, DISTANCE, active.id);
        chunk = ((ChunkFutureAccess) source).asyncMaps$request(active.pos.x, active.pos.z, ChunkStatus.STRUCTURE_STARTS, true);
        return null;
    }

    private ItemStack waiting(String phase) {
        if (++waitingTicks % 400 == 0) {
            LOG.debug("Adventure map {} waiting phase={} ticks={} requests={} chunk={} previewRows={}",
                    owner.getUUID(), phase, waitingTicks, requests, active == null ? null : active.pos,
                    preview == null ? 0 : preview.rows());
        }
        return null;
    }

    private boolean closer(Candidate a, Candidate b) {
        return a.locate().distSqr(origin) < b.locate().distSqr(origin);
    }

    private ItemStack finish(Executor executor) {
        if (best == null) {
            LOG.debug("Adventure map {} exhausted requests={} skipped={}", owner.getUUID(), requests, skipped);
            return ItemStack.EMPTY;
        }
        LOG.debug("Adventure map {} preview target={} position={} requests={} skipped={}", owner.getUUID(),
                best.target.structure.getRegisteredName(), best.locate(), requests, skipped);
        preview = new MapPreview(level, best.locate(), request);
        samples = CompletableFuture.runAsync(preview::sample, executor);
        return null;
    }

    private boolean usable(StructureStart found) {
        return found != null && found.isValid() && (!request.getBoolean("unexplored") || found.canBeReferenced());
    }

    private void release(Candidate candidate) {
        if (candidate != null) level.getChunkSource().removeRegionTicket(TICKET, candidate.pos, DISTANCE, candidate.id);
    }

    void close() {
        if (preview != null) preview.cancel();
        release(active);
        release(best);
    }
}
