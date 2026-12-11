package com.github.xandergos.terraindiffusionmc.diagnostic;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Isolated native-server integration audit; never included in release jars. */
public final class FastLocateAudit {
    private static final class Recorder implements CommandSource {
        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<String> teleportSuggestions = new CopyOnWriteArrayList<>();
        final CompletableFuture<Long> resultTime = new CompletableFuture<>();
        final CompletableFuture<Long> summaryTime = new CompletableFuture<>();
        public void sendSystemMessage(Component text) {
            String message = text.getString();
            messages.add(message);
            if (message.startsWith("[td-locate] SUMMARY")) summaryTime.complete(System.nanoTime());
            if (message.startsWith("[td-locate] FOUND")) {
                for (Component part : text.toFlatList()) {
                    var event = part.getStyle().getClickEvent();
                    if (event != null && event.getAction() == net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND)
                        teleportSuggestions.add(event.getValue());
                }
            }
            if (message.startsWith("[td-locate] FOUND") || message.startsWith("[td-locate] EXHAUSTED")
                    || message.startsWith("[td-locate] ERROR")) resultTime.complete(System.nanoTime());
            System.out.println("FAST_LOCATE_AUDIT " + message);
        }
        public boolean acceptsSuccess() { return true; }
        public boolean acceptsFailure() { return true; }
        public boolean shouldInformAdmins() { return false; }
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
    private static int command(MinecraftServer server, CommandSourceStack source, String command) throws Exception {
        return server.submit(() -> execute(source, command)).get(20, TimeUnit.SECONDS);
    }
    private static int execute(CommandSourceStack source, String command) {
        try { return source.getServer().getCommands().getDispatcher().execute(command, source); }
        catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) { throw new IllegalStateException(e); }
    }
    private static long awaitIdle(MinecraftServer server, CommandSourceStack source) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(360), maxCallback = 0;
        while (System.nanoTime() < until) {
            Thread.sleep(250);
            long start = System.nanoTime();
            int active = command(server, source, "td-locate status");
            maxCallback = Math.max(maxCallback, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (active == 0) return maxCallback;
        }
        throw new IllegalStateException("Fast locate failed to drain within 360 seconds");
    }
    private static BlockPos found(Recorder recorder) {
        var regex = Pattern.compile("\\[td-locate] FOUND .*?\\[(-?\\d+), (-?\\d+), (-?\\d+)]");
        for (String message : recorder.messages) {
            var match = regex.matcher(message);
            if (match.find()) return new BlockPos(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)));
        }
        throw new IllegalStateException("No verified result: " + recorder.messages.stream().filter(m -> !m.contains("RUNNING")).toList());
    }
    static String benchmarkBiomes(MinecraftServer server) throws Exception {
        var level = server.overworld();
        var results = new com.google.gson.JsonArray();
        int scale = com.github.xandergos.terraindiffusionmc.world.WorldScaleManager.getCurrentScale();
        require(scale == 1 || scale == 6, "Unsupported locate benchmark scale: " + scale);
        // Recorded biome survey at this origin on seed -4246927325587241764, scale 1.
        record Search(int x, int z, String target, boolean required, int radius) {}
        String prefix = "terrain-diffusion-mc:ecology/";
        for (Search search : scale == 6 ? List.<Search>of() : List.of(new Search(-7792, 176, prefix + "boreal_forest", true, 8192),
                new Search(-7792, 176, prefix + "riparian_forest", false, 8192),
                new Search(-7792, 176, prefix + "boreal_forest", true, 8192),
                new Search(32256, -32768, "#terrain-diffusion-mc:ecology", false, 8192),
                new Search(32256, -32768, prefix + "temperate_forest", false, 8192),
                new Search(-7792, 176, prefix + "tropical_forest", false, 65536),
                new Search(-7792, 176, prefix + "desert", false, 65536))) {
            String target = search.target();
            Recorder recorder = new Recorder();
            var source = server.submit(() -> server.createCommandSourceStack().withSource(recorder)
                    .withPermission(4).withLevel(level).withPosition(new Vec3(search.x(), 128, search.z()))).get();
            long start = System.nanoTime();
            require(command(server, source, "td-locate biome " + target + " " + search.radius() + " 90") == 1,
                    "Search was rejected");
            long elapsed = TimeUnit.NANOSECONDS.toMillis(recorder.resultTime.get(180, TimeUnit.SECONDS) - start);
            awaitIdle(server, source);
            var result = new com.google.gson.JsonObject();
            result.addProperty("biome", target);
            result.addProperty("originX", search.x());
            result.addProperty("originZ", search.z());
            result.addProperty("radius", search.radius());
            result.addProperty("elapsedMs", elapsed);
            boolean exhausted = recorder.messages.stream().anyMatch(m -> m.startsWith("[td-locate] EXHAUSTED"));
            require(!exhausted || !search.required(), "Expected a boreal forest at the survey site");
            result.addProperty("found", !exhausted);
            if (!exhausted) {
                BlockPos pos = found(recorder);
                var actual = server.submit(() -> level.getChunkSource().getGenerator().getBiomeSource().getNoiseBiome(
                        pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2, level.getChunkSource().randomState().sampler())).get();
                String matched = actual.unwrapKey().orElseThrow().location().toString();
                require(target.startsWith("#") ? actual.is(net.minecraft.tags.TagKey.create(Registries.BIOME,
                        ResourceLocation.parse(target.substring(1)))) : matched.equals(target), "Biome mismatch");
                result.addProperty("matched", matched);
                result.addProperty("coordinates", pos.toShortString());
                result.addProperty("distance", Math.round(Math.hypot(pos.getX() - search.x(), pos.getZ() - search.z())));
            }
            results.add(result);
        }
        int collectionRadius = scale == 6 ? 131072 : 65536;
        var collection = benchmarkCollection(server, collectionRadius);
        var resumed = benchmarkCollection(server, collectionRadius);
        require(resumed.getAsJsonArray("ids").asList().containsAll(collection.getAsJsonArray("ids").asList()),
                "Repeat collection lost previously confirmed biomes");
        return "{\"event\":\"biome_locate_benchmark\",\"status\":\"passed\",\"scale\":" + scale + ",\"searches\":" + results
                + ",\"collection\":" + collection + ",\"repeatCollection\":" + resumed + "}";
    }

    private static com.google.gson.JsonObject benchmarkCollection(MinecraftServer server, int radius) throws Exception {
        var level = server.overworld();
        // Use a fresh origin outside all seven single-target search boxes.
        int x = 150000, z = -150000;
        Recorder recorder = new Recorder();
        var source = server.submit(() -> server.createCommandSourceStack().withLevel(level).withPermission(4)
                .withPosition(new Vec3(x, 128, z)).withSource(recorder)).get();
        long start = System.nanoTime();
        require(command(server, source, "td-locate biomes " + radius + " 45") == 1, "Collection rejected");
        long first = recorder.resultTime.get(100, TimeUnit.SECONDS);
        long done = recorder.summaryTime.get(100, TimeUnit.SECONDS);
        awaitIdle(server, source);
        int summary = java.util.stream.IntStream.range(0, recorder.messages.size())
                .filter(i -> recorder.messages.get(i).startsWith("[td-locate] SUMMARY")).findFirst().orElseThrow();
        var positions = new java.util.LinkedHashMap<String, BlockPos>();
        var pattern = Pattern.compile("^\\[td-locate] FOUND ([a-z0-9_.-]+:[a-z0-9_./-]+) .*?\\[(-?\\d+), (-?\\d+), (-?\\d+)]");
        var live = new java.util.HashMap<String, BlockPos>();
        var stored = new java.util.HashSet<String>();
        for (int i = 0; i < recorder.messages.size(); i++) {
            String message = recorder.messages.get(i);
            if (!message.startsWith("[td-locate] FOUND")) continue;
            var m = pattern.matcher(message);
            require(m.find(), "Malformed collection row: " + message);
            var pos = new BlockPos(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
            if (i < summary) {
                require(live.put(m.group(1), pos) == null, "Duplicate live biome");
            } else {
                require(positions.put(m.group(1), pos) == null, "Duplicate summary biome");
                if (message.endsWith(" · 생성된 청크에서 확인")) stored.add(m.group(1));
            }
            require(Math.abs(pos.getX() - x) <= radius && Math.abs(pos.getZ() - z) <= radius, "Out of range: " + pos);
            require(recorder.teleportSuggestions.contains("/tp @s " + pos.getX() + " " + pos.getY() + " " + pos.getZ()),
                    "Missing clickable coordinate: " + message);
        }
        require(positions.size() >= 2 && live.equals(positions), "Live discoveries differ from final list");
        var possible = server.submit(() -> {
            var active = level.getChunkSource().getGenerator().getBiomeSource();
            var td = com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources.find(active);
            var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
            var palette = new java.util.TreeSet<String>();
            if (td.naturalBiomes()) {
                var names = com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.BIOMES;
                boolean showcase = !td.ecologyShowcase().isEmpty();
                for (var name : showcase ? List.of(td.ecologyShowcase()) : names) palette.add("terrain-diffusion-mc:ecology/" + name);
                palette.addAll(List.of("minecraft:ocean", "minecraft:cold_ocean", "minecraft:frozen_ocean", "minecraft:warm_ocean",
                        "minecraft:beach", "minecraft:snowy_beach", "minecraft:stony_shore", "terralith:deep_warm_ocean"));
                if (!showcase) {
                    palette.add("terralith:gravel_beach");
                    com.github.xandergos.terraindiffusionmc.pipeline.TerralithBiomeClassifier.biomeNames().stream()
                            .filter(n -> n.startsWith("terralith:cave/")).forEach(palette::add);
                    for (String id : List.of("biomesoplenty:seasonal_forest", "biomesoplenty:lavender_field", "biomesoplenty:redwood_forest", "regions_unexplored:maple_forest")) {
                        if (registry.getHolder(net.minecraft.resources.ResourceKey.create(Registries.BIOME,ResourceLocation.parse(id))).filter(h -> h.is(
                                net.minecraft.tags.TagKey.create(Registries.BIOME,ResourceLocation.parse("terrain-diffusion-mc:regional_overlay")))).isPresent()) palette.add(id);
                    }
                }
                if (active != td) {
                    var roots = palette.stream().map(id -> registry.getHolderOrThrow(net.minecraft.resources.ResourceKey.create(
                            Registries.BIOME, ResourceLocation.parse(id)))).collect(java.util.stream.Collectors.<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>toSet());
                    palette.clear();
                    com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources.locateOutputs(active, td, roots)
                            .forEach(h -> palette.add(h.unwrapKey().orElseThrow().location().toString()));
                }
            } else td.locatePalette(active).forEach(h -> palette.add(h.unwrapKey().orElseThrow().location().toString()));
            try {
                com.github.xandergos.terraindiffusionmc.world.StoredBiomeSurvey.riverCandidates(registry)
                        .forEach(h -> palette.add(h.unwrapKey().orElseThrow().location().toString()));
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            return palette;
        }).get();
        for (var entry : positions.entrySet()) {
            var pos = entry.getValue();
            require((pos.getX() & 3) == 0 && (pos.getZ() & 3) == 0 && (pos.getY() & 3) == 0 && !level.isOutsideBuildHeight(pos), "Invalid quart: " + pos);
            String actual = stored.contains(entry.getKey()) ? storedId(server,pos) : server.submit(() -> level.getChunkSource().getGenerator().getBiomeSource()
                        .getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2,
                                level.getChunkSource().randomState().sampler()).unwrapKey().orElseThrow().location().toString()).get();
            require(entry.getKey().equals(actual), "Inexact collection result: " + entry + " actual=" + actual);
            if (stored.contains(actual) || level.getChunkSource().getGenerator().getBiomeSource() !=
                    com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource()))
                possible.add(actual); // independently observed writer/injector output
            require(possible.contains(actual), "Unaccounted-for source producer: " + actual);
        }
        require(recorder.messages.get(summary).contains("찾음 " + positions.size() + "/" + possible.size() + ","), "Incorrect final count");
        var missing = new java.util.TreeSet<>(possible); missing.removeAll(positions.keySet());
        var reported = new java.util.TreeSet<String>();
        for (String row : recorder.messages.subList(summary+1,recorder.messages.size())) if (row.startsWith("[td-locate] 이번 탐색에서 못 찾은 후보"))
            Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+").matcher(row).results().forEach(m -> reported.add(m.group()));
        require(missing.equals(reported), "Missing list mismatch: expected " + missing + " got " + reported);
        Recorder cancelled = new Recorder();
        var cancelSource = source.withSource(cancelled);
        server.submit(() -> {
            require(execute(cancelSource, "td-locate biomes") == 1, "Default collection rejected");
            require(execute(cancelSource, "td-locate biome " + positions.keySet().iterator().next()) == 0, "Busy guard broken");
            require(execute(cancelSource, "td-locate cancel") == 1, "Collection cancellation rejected");
        }).get();
        awaitIdle(server, cancelSource);
        require(cancelled.messages.stream().noneMatch(m -> m.startsWith("[td-locate] FOUND") || m.startsWith("[td-locate] SUMMARY")),
                "Published results after cancellation");
        var result = new com.google.gson.JsonObject();
        result.addProperty("radius", radius);
        result.addProperty("originX", x);
        result.addProperty("originZ", z);
        result.addProperty("found", positions.size());
        result.addProperty("eligible", possible.size());
        var ids = new com.google.gson.JsonArray();
        positions.keySet().forEach(ids::add);
        result.add("ids", ids);
        result.add("missing", new com.google.gson.Gson().toJsonTree(missing));
        result.add("storedIds", new com.google.gson.Gson().toJsonTree(stored));
        var outerIds = new com.google.gson.JsonArray();
        int maxAxisDisplacement = 0;
        double maxHorizontalDistance = 0;
        for (var entry : positions.entrySet()) {
            var pos = entry.getValue();
            int dx = Math.abs(pos.getX() - x), dz = Math.abs(pos.getZ() - z);
            int displacement = Math.max(dx, dz);
            maxAxisDisplacement = Math.max(maxAxisDisplacement, displacement);
            maxHorizontalDistance = Math.max(maxHorizontalDistance, Math.hypot(dx, dz));
            if (displacement > 65536) outerIds.add(entry.getKey());
        }
        result.add("idsBeyond65536", outerIds);
        result.addProperty("maxAxisDisplacement", maxAxisDisplacement);
        result.addProperty("maxHorizontalDistance", Math.round(maxHorizontalDistance));
        result.addProperty("allWithin45s", missing.isEmpty() && done-start <= TimeUnit.SECONDS.toNanos(45));
        result.addProperty("firstMs", TimeUnit.NANOSECONDS.toMillis(first - start));
        result.addProperty("totalMs", TimeUnit.NANOSECONDS.toMillis(done - start));
        result.addProperty("exact", true);
        result.addProperty("cancelled", true);
        return result;
    }

    /** Re-read the actual FULL chunk quart. No source fallback and no chunk ticket. */
    private static String storedId(MinecraftServer server, BlockPos pos) throws Exception {
        var level=server.overworld(); var cp=new net.minecraft.world.level.ChunkPos(pos);
        String loaded = server.submit(() -> {
            var chunk=level.getChunkSource().getChunkNow(cp.x,cp.z);
            return chunk==null ? null : chunk.getNoiseBiome(pos.getX()>>2,pos.getY()>>2,pos.getZ()>>2).unwrapKey().orElseThrow().location().toString();
        }).get();
        if (loaded!=null) return loaded;
        var region=server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("region/r."+cp.getRegionX()+"."+cp.getRegionZ()+".mca");
        require(java.nio.file.Files.isRegularFile(region), "Missing stored region " + cp);
        var tag=level.getChunkSource().chunkMap.read(cp).get().orElseThrow();
        require("minecraft:full".equals(tag.getString("Status")) && tag.getInt("xPos")==cp.x && tag.getInt("zPos")==cp.z, "Not a full witness chunk");
        for (var value : tag.getList("sections",10)) {
            var section=(net.minecraft.nbt.CompoundTag)value;
            if (section.getByte("Y") != (pos.getY()>>4)) continue;
            var biome=section.getCompound("biomes"); var names=biome.getList("palette",8);
            if (names.size()==1) return names.getString(0);
            int bits=net.minecraft.util.Mth.ceillog2(names.size()), per=64/bits;
            int i=((pos.getY()&15)>>2)*16 + ((pos.getZ()&15)>>2)*4 + ((pos.getX()&15)>>2);
            return names.getString((int)(biome.getLongArray("data")[i/per] >>> ((i%per)*bits)) & ((1<<bits)-1));
        }
        throw new IllegalStateException("No stored quart: " + pos);
    }

    public static String run(MinecraftServer server) throws Exception {
        Recorder recorder = new Recorder();
        var level = server.overworld();
        var source = server.submit(() -> server.createCommandSourceStack().withSource(recorder)
                .withPermission(4).withLevel(level).withPosition(new Vec3(-2179, 128, 3517))).get();
        String biome = "#terrain-diffusion-mc:ecology";
        require(command(server, source, "td-locate biome #terrain-diffusion-mc:missing") == 0, "Missing biome tag accepted");
        require(command(server, source, "td-locate structure #terrain-diffusion-mc:missing") == 0, "Missing structure tag accepted");
        for (String input : List.of("td-locate biome #terrain-diffusion-mc:e", "td-locate structure #minecraft:v")) {
            var suggestions = server.submit(() -> {
                var dispatcher = server.getCommands().getDispatcher();
                return dispatcher.getCompletionSuggestions(dispatcher.parse(input, source));
            }).get().get(10, TimeUnit.SECONDS);
            require(suggestions.getList().stream().anyMatch(s -> s.getText().startsWith("#")), "Missing tag suggestions: " + input);
        }
        server.submit(() -> {
            var dispatcher = server.getCommands().getDispatcher();
            var parsed = dispatcher.parse("td-locate biome " + biome + " 131072 1800", source);
            require(!parsed.getReader().canRead() && parsed.getExceptions().isEmpty(), "Expanded limits did not parse");
            return null;
        }).get();
        long started = System.nanoTime();
        require(command(server, source, "td-locate biome " + biome + " 8192 300") == 1, "Biome tag start rejected");
        long admissionMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        long maxCallback = awaitIdle(server, source);
        long biomeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        BlockPos pos = found(recorder);
        require(server.submit(() -> {
            var generator = level.getChunkSource().getGenerator();
            var actual = generator.getBiomeSource().getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2,
                    level.getChunkSource().randomState().sampler());
            return actual.is(net.minecraft.tags.TagKey.create(Registries.BIOME, ResourceLocation.parse(biome.substring(1))));
        }).get(30, TimeUnit.SECONDS), "Returned biome does not match exact source");
        recorder.messages.clear();
        started = System.nanoTime();
        String structureId = System.getProperty("td.streamsProbe.fastLocateStructure", "#minecraft:village");
        require(command(server, source, "td-locate structure " + structureId + " 8192 300") == 1, "Structure tag start rejected");
        maxCallback = Math.max(maxCallback, awaitIdle(server, source));
        long structureMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        BlockPos structurePos = found(recorder);
        var chunk = level.getChunkSource().getChunkFuture(structurePos.getX() >> 4, structurePos.getZ() >> 4,
                ChunkStatus.STRUCTURE_STARTS, true).get(60, TimeUnit.SECONDS).orElseThrow(() -> new IllegalStateException("Missing verified chunk"));
        require(server.submit(() -> {
            var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            var message = recorder.messages.stream().filter(m -> m.startsWith("[td-locate] FOUND")).findFirst().orElseThrow();
            String matchedId = message.substring("[td-locate] FOUND ".length()).split(" ")[0];
            var holder = registry.getHolder(net.minecraft.resources.ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse(matchedId))).orElseThrow();
            var actual = chunk.getStartForStructure(holder.value());
            boolean requested = structureId.startsWith("#")
                    ? holder.is(net.minecraft.tags.TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(structureId.substring(1))))
                    : matchedId.equals(structureId);
            return requested && actual != null && actual.isValid();
        }).get(), "Returned structure has no valid actual start");
        recorder.messages.clear();
        require(command(server, source, "td-locate structure minecraft:stronghold 8192") == 0, "Unsupported placement admitted");
        recorder.messages.clear();
        server.submit(() -> {
            require(execute(source, "td-locate biome " + biome + " 8192") == 1, "Cancellation fixture start");
            require(execute(source, "td-locate biome " + biome) == 0, "Second job admitted");
            require(execute(source, "td-locate cancel") == 1, "Cancel rejected");
            return null;
        }).get();
        awaitIdle(server, source);
        require(recorder.messages.stream().noneMatch(m -> m.startsWith("[td-locate] FOUND")), "Result published after cancellation");
        return "{\"event\":\"fast_locate_audit\",\"status\":\"passed\",\"biomeMs\":" + biomeMs
                + ",\"structureMs\":" + structureMs + ",\"admissionMs\":" + admissionMs
                + ",\"maxServerCallbackMs\":" + maxCallback + ",\"tagSuggestions\":true,\"expandedLimits\":true,\"exactBiome\":true,\"validStructureStart\":true,\"cancelledNoResult\":true}";
    }
}
