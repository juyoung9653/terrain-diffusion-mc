import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyContourBanks;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenySpillPolicy;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.hydrology.EdgeFlowBridge;
import com.google.gson.GsonBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Runs the production bank policy on the original experiment's inputs and water update model. */
public final class ContourProductionCheck {
    private static final int W = RouteExperiment.W, H = RouteExperiment.H;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    private record Input(OrogenyWaterTile tile, short[][] ground) {}
    private record Case(Map<String, Object> measurements, EdgeExperiment.Trial experimental) {}
    private record Difference(String layer, Integer expected, Integer actual) {}
    private record CellDifference(int x, int z, List<Difference> differences) {}

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void checkWet(Input before, OrogenyWaterTile actual) {
        var expected = before.tile();
        require(Arrays.deepEquals(expected.waterY, actual.waterY), "Contour changed water columns");
        require(Arrays.deepEquals(expected.downstreamX, actual.downstreamX)
                && Arrays.deepEquals(expected.downstreamZ, actual.downstreamZ), "Contour changed downstream direction");
        for (int z = 0; z < actual.height; z++) for (int x = 0; x < actual.width; x++) {
            if (expected.waterY[z][x] != NONE) {
                require(expected.surfaceY[z][x] == actual.surfaceY[z][x], "Contour changed the wet bed");
                require(expected.channelWidth[z][x] == actual.channelWidth[z][x]
                        && expected.channelOffset[z][x] == actual.channelOffset[z][x], "Contour changed channel width or center");
            }
            if (protectedAt(expected, z, x)) {
                require(expected.surfaceY[z][x] == actual.surfaceY[z][x] && actual.contourBank(z, x) == NONE,
                        "Contour changed a protected bank at " + x + "," + z);
            }
            require(expected.isLake[z][x] == actual.isLake[z][x]
                    && expected.nearMouth[z][x] == actual.nearMouth[z][x]
                    && expected.coastalLink[z][x] == actual.coastalLink[z][x], "Protection flags changed");
        }
    }

    private static boolean protectedAt(OrogenyWaterTile tile, int z, int x) {
        return tile.isLake[z][x] || tile.nearMouth[z][x] || tile.coastalLink[z][x];
    }

    private static void copyCell(OrogenyWaterTile from, int z, int x, OrogenyWaterTile to, int row, int col) {
        to.surfaceY[row][col] = from.surfaceY[z][x];
        to.waterY[row][col] = from.waterY[z][x];
        to.downstreamX[row][col] = from.downstreamX[z][x];
        to.downstreamZ[row][col] = from.downstreamZ[z][x];
        to.channelWidth[row][col] = from.channelWidth[z][x];
        to.channelOffset[row][col] = from.channelOffset[z][x];
        to.isLake[row][col] = from.isLake[z][x];
        to.coastalLink[row][col] = from.coastalLink[z][x];
        to.nearMouth[row][col] = from.nearMouth[z][x];
        to.loweredSources[row][col] = from.loweredSources[z][x];
    }

    private static Input crop(Input input, int x0, int z0, int width, int height) {
        var t = new OrogenyWaterTile(input.tile().minX + x0, input.tile().minZ + z0, width, height);
        short[][] g = new short[height][width];
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            copyCell(input.tile(), z + z0, x + x0, t, z, x);
            g[z][x] = input.ground()[z + z0][x + x0];
        }
        return new Input(t, g);
    }

    private static void blend(Input input) {
        var before = crop(input, 0, 0, input.tile().width, input.tile().height);
        OrogenyContourBanks.blend(input.tile(), input.ground(), m -> m);
        require(Arrays.deepEquals(before.ground(), input.ground()), "Production contour edited raw input");
        checkWet(before, input.tile());
    }

    private static boolean[] selection(RouteExperiment.Model reference) {
        boolean[] selected = new boolean[W * H];
        for (int z = 0; z < H; z++) for (int x = 0; x < W; x++) {
            int i = z * W + x;
            if (reference.source[i] != NONE || reference.bed[i] == reference.in.raw[i]) continue;
            for (int d = 0; d < DX.length; d++) {
                int nx = x + DX[d], nz = z + DZ[d];
                if (nx >= 0 && nz >= 0 && nx < W && nz < H && reference.source[nz * W + nx] != NONE) {
                    selected[nz * W + nx] = true;
                }
            }
        }
        return selected;
    }

    private static Input routed(RouteExperiment.Terrain terrain) {
        var tile = terrain.plan();
        ValleyRoute.route(tile, terrain.ground);
        return new Input(tile, terrain.ground);
    }

    private static Map<String, Number> measure(EdgeExperiment.Trial reusable, OrogenyWaterTile tile) {
        reusable.result.clear();
        Arrays.fill(reusable.m.flow, NONE);
        Arrays.fill(reusable.m.flowLevel, NONE);
        int peak = reusable.place(tile);
        require(peak == reusable.maxWater, "Production changed the upper source height");
        reusable.m.settle(peak);
        reusable.m.edges();
        reusable.inspect();
        return new LinkedHashMap<>(reusable.result);
    }

    private static int[] drySeals(Input input) {
        var tile = input.tile();
        int blocks = 0, columns = 0, highest = 0, outsideContours = 0, capped = 0;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            if (tile.waterY[z][x] != NONE || tile.isLake[z][x]) continue;
            int surface = floor(input, z, x), top = surface;
            for (int d = 0; d < DX.length; d++) {
                int nz = z + DZ[d], nx = x + DX[d];
                if (nx < 0 || nx >= tile.width || nz < 0 || nz >= tile.height || tile.waterY[nz][nx] == NONE) continue;
                int seal = OrogenySpillPolicy.bankSealTop(tile, z, x, nz, nx);
                int goal = tile.contourBank(z, x);
                if (goal != NONE && seal != NONE) {
                    require(seal <= goal, "Production bank seal exceeded the planned contour");
                    if (seal < tile.waterY[nz][nx]) capped++;
                }
                top = Math.max(top, seal);
            }
            int add = top - surface;
            if (add <= 0) continue;
            blocks += add;
            columns++;
            highest = Math.max(highest, add);
            if (tile.contourBank(z, x) == NONE) outsideContours += add;
            tile.surfaceY[z][x] = (short) top;
        }
        return new int[]{blocks, columns, highest, outsideContours, capped};
    }

    private static Case trial(RouteExperiment.Terrain terrain, int phase) throws Exception {
        var ref = new RouteExperiment.Model(terrain, "F");
        boolean[] selected = selection(ref);
        var experimental = new EdgeExperiment.Trial(ref, selected, "K");
        var ordinary = new EdgeExperiment.Trial(ref, selected, "P");
        var input = routed(terrain);
        blend(input);
        var withoutSeal = measure(ordinary, input.tile());
        int different = 0, maximum = 0, changed = 0;
        for (int z = 0; z < H; z++) for (int x = 0; x < W; x++) {
            if (input.tile().waterY[z][x] != NONE) continue;
            int y = floor(input, z, x), i = z * W + x;
            if (y != terrain.ground[z][x]) changed++;
            if (y == experimental.m.floor[i]) continue;
            different++;
            maximum = Math.max(maximum, Math.abs(y - experimental.m.floor[i]));
        }
        int[] seal = drySeals(input);
        var withSeal = seal[0] > 0 ? measure(ordinary, input.tile()) : withoutSeal;
        var measurements = Map.<String, Object>ofEntries(
                Map.entry("id", terrain.site.id()), Map.entry("phase", phase), Map.entry("width", 2 * terrain.radius + 1),
                Map.entry("groundSha256", EdgeHoldout.signature(terrain.raw)), Map.entry("experimental", experimental.result),
                Map.entry("production", withoutSeal), Map.entry("withSeal", withSeal),
                Map.entry("geometry", Map.of("differentDryColumns", different, "maxDryDifference", maximum, "changedProductionBanks", changed)),
                Map.entry("seal", Map.of("blocks", seal[0], "columns", seal[1], "maxHeight", seal[2], "outsideContours", seal[3], "cappedFaces", seal[4])));
        return new Case(measurements, experimental);
    }

    private static int floor(Input input, int z, int x) {
        int top = input.tile().surfaceY[z][x];
        return top == NONE ? input.ground()[z][x] : top;
    }

    private static Map<String, Integer> liveFlow(Input input) {
        var tile = input.tile();
        int width = tile.width, height = tile.height;
        int[] floor = new int[width * height], water = new int[width * height], center = new int[width];
        int cut = 0, fill = 0, above = 0, sourceUphill = 0, top = NONE, previous = Integer.MAX_VALUE;
        for (int x = 0; x < width; x++) {
            int first = height, last = -1, count = 0;
            for (int z = 0; z < height; z++) {
                int i = z * width + x;
                int y = floor[i] = floor(input, z, x);
                int source = water[i] = tile.waterY[z][x];
                int raw = input.ground()[z][x];
                if (source == NONE) {
                    cut += Math.max(0, raw - y);
                    fill += Math.max(0, y - raw);
                    continue;
                }
                require(source > y, "Production created a dry source");
                if (source > raw) above++;
                top = Math.max(top, source);
                first = Math.min(first, z);
                last = Math.max(last, z);
                count++;
            }
            require(first <= last && last - first + 1 == count, "Production reach changed the contiguous river mask");
            center[x] = (first + last) / 2;
            int source = water[center[x] * width + x];
            if (source > previous) sourceUphill++;
            previous = source;
        }
        var probe = new EdgeFlowBridge(width, height, floor, water);
        int wetPeak = 0, disconnectedPeak = 0, uphillAtEnd = 0;
        for (int step = 0; step <= 80; step++) {
            if (step > 0) probe.step();
            wetPeak = Math.max(wetPeak, probe.wet());
            if (step % 20 == 0) disconnectedPeak = Math.max(disconnectedPeak, probe.disconnected());
        }
        previous = Integer.MAX_VALUE;
        for (int x = 0; x < width; x++) {
            int i = center[x] * width + x, y = water[i];
            while (y < top && probe.get(i, y + 1) != 0) y++;
            if (y > previous) uphillAtEnd++;
            previous = y;
        }
        return Map.of("wetBanksPeak", wetPeak, "wetBanksAt80", probe.wet(), "disconnectedPeak", disconnectedPeak,
                "disconnectedAt80", probe.disconnected(), "sourceUphill", sourceUphill, "settledUphillAt80", uphillAtEnd,
                "bankCuts", cut, "bankFill", fill, "aboveGround", above);
    }

    private static Map<String, Object> liveTrial(RouteExperiment.Terrain terrain, int phase, EdgeExperiment.Trial experimental) {
        var v3 = new Input(terrain.plan(), terrain.ground);
        var v4 = new Input(terrain.plan(), terrain.ground);
        short[][] original = Arrays.stream(terrain.ground).map(short[]::clone).toArray(short[][]::new);
        OrogenySpillPolicy.fitPlains(v3.tile(), terrain.ground, m -> m);
        OrogenySpillPolicy.fitContours(v4.tile(), terrain.ground, m -> m);
        require(v4.tile().fitsContours(), "Production trigger did not run contour grading");
        require(Arrays.deepEquals(original, terrain.ground), "Production pipeline changed input heights");
        int moved = 0, changedBed = 0, depths = 0, alteredSources = 0;
        for (int x = 0; x < W; x++) {
            int first3 = H, first4 = H, count3 = 0, count4 = 0;
            for (int z = 0; z < H; z++) {
                if (v3.tile().waterY[z][x] != NONE) { first3 = Math.min(first3, z); count3++; }
                if (v4.tile().waterY[z][x] != NONE) { first4 = Math.min(first4, z); count4++; }
            }
            require(count3 == count4 && count4 == 2 * terrain.radius + 1, "Production route changed the channel width");
            if (first3 != first4) moved++;
            for (int offset = 0; offset < count4; offset++) {
                int z3 = first3 + offset, z4 = first4 + offset;
                int water3 = v3.tile().waterY[z3][x], water4 = v4.tile().waterY[z4][x];
                int bed3 = v3.tile().surfaceY[z3][x], bed4 = v4.tile().surfaceY[z4][x];
                if (water3 != water4) alteredSources++;
                if (bed3 != bed4) changedBed++;
                if (water3 - bed3 != water4 - bed4) depths++;
            }
        }
        var spatial = compareExactCells(experimental, v4);
        var dryV3 = liveFlow(v3);
        var dryV4 = liveFlow(v4);
        int[] sealV3 = drySeals(v3), sealV4 = drySeals(v4);
        return Map.ofEntries(Map.entry("id", terrain.site.id()), Map.entry("phase", phase),
                Map.entry("v3Bare", dryV3), Map.entry("v4Bare", dryV4),
                Map.entry("v3WithSeal", sealV3[0] > 0 ? liveFlow(v3) : dryV3),
                Map.entry("v4WithSeal", sealV4[0] > 0 ? liveFlow(v4) : dryV4),
                Map.entry("spatial", spatial),
                Map.entry("spatialWithSeal", sealV4[0] > 0 ? compareExactCells(experimental, v4) : spatial),
                Map.entry("v3SealBlocks", sealV3[0]), Map.entry("v4SealBlocks", sealV4[0]),
                Map.entry("movedCrossSections", moved), Map.entry("changedSourceHeights", alteredSources),
                Map.entry("changedDepths", depths), Map.entry("changedBedHeights", changedBed));
    }

    /** Compare the presence and height of all three layers independently at the original coordinates. */
    private static Map<String, Object> compareExactCells(EdgeExperiment.Trial experimental, Input production) {
        var tile = production.tile();
        var positions = new ArrayList<CellDifference>();
        int waterColumns = 0, bedColumns = 0, dryColumns = 0;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            int i = z * tile.width + x, expectedWater = experimental.m.source[i], actualWater = tile.waterY[z][x];
            int expectedBed = expectedWater == NONE ? NONE : experimental.m.bed[i];
            int actualBed = actualWater == NONE ? NONE : tile.surfaceY[z][x];
            int expectedDry = expectedWater == NONE ? experimental.m.floor[i] : NONE;
            int actualDry = actualWater == NONE ? floor(production, z, x) : NONE;
            if (expectedWater == actualWater && expectedBed == actualBed && expectedDry == actualDry) continue;
            var layers = new ArrayList<Difference>(3);
            if (expectedWater != actualWater) {
                waterColumns++;
                layers.add(new Difference("water", height(expectedWater), height(actualWater)));
            }
            if (expectedBed != actualBed) {
                bedColumns++;
                layers.add(new Difference("bed", height(expectedBed), height(actualBed)));
            }
            if (expectedDry != actualDry) {
                dryColumns++;
                layers.add(new Difference("dry", height(expectedDry), height(actualDry)));
            }
            positions.add(new CellDifference(tile.minX + x, tile.minZ + z, layers));
        }
        return Map.of("checkedColumns", tile.width * tile.height, "differentColumns", positions.size(),
                "waterColumns", waterColumns, "bedColumns", bedColumns, "dryColumns", dryColumns, "positions", positions);
    }

    private static Integer height(int value) {
        return value == NONE ? null : value;
    }

    private static Input rotate(Input original) {
        var source = original.tile();
        var rotation = new OrogenyWaterTile(-source.minZ - source.height, source.minX, source.height, source.width);
        short[][] g = new short[rotation.height][rotation.width];
        for (int z = 0; z < source.height; z++) for (int x = 0; x < source.width; x++) {
            int col = source.height - z - 1;
            copyCell(source, z, x, rotation, x, col);
            rotation.downstreamX[x][col] = (byte) -source.downstreamZ[z][x];
            rotation.downstreamZ[x][col] = source.downstreamX[z][x];
            g[x][col] = original.ground()[z][x];
        }
        return new Input(rotation, g);
    }

    private static Input reflect(Input original) {
        var source = original.tile();
        var mirror = new OrogenyWaterTile(source.minX, -source.minZ - source.height, source.width, source.height);
        short[][] g = new short[mirror.height][mirror.width];
        for (int z = 0; z < source.height; z++) for (int x = 0; x < source.width; x++) {
            int row = source.height - z - 1;
            copyCell(source, z, x, mirror, row, x);
            mirror.downstreamZ[row][x] = (byte) -source.downstreamZ[z][x];
            g[row][x] = original.ground()[z][x];
        }
        return new Input(mirror, g);
    }

    private static Map<String, Integer> compare(Input expected, Input actual) {
        int different = 0, targets = 0, max = 0, edits = 0;
        for (int z = 0; z < expected.tile().height; z++) for (int x = 0; x < expected.tile().width; x++) {
            int delta = Math.abs(floor(expected, z, x) - floor(actual, z, x));
            if (delta > 0) different++;
            if (expected.tile().contourBank(z, x) != actual.tile().contourBank(z, x)) targets++;
            max = Math.max(delta, max);
            if (floor(actual, z, x) != actual.ground()[z][x] && actual.tile().waterY[z][x] == NONE) edits++;
        }
        return Map.of("differentColumns", different, "differentTargets", targets, "maxDifference", max, "editedDryColumns", edits);
    }

    private static Map<String, Object> orientations(Input routed) {
        int width = routed.tile().width, height = routed.tile().height;
        var normal = crop(routed, 0, 0, width, height);
        blend(normal);
        var controls = new LinkedHashMap<String, Object>();
        Input turned = routed;
        for (int turn = 1; turn <= 3; turn++) {
            turned = rotate(turned);
            var model = crop(turned, 0, 0, turned.tile().width, turned.tile().height);
            blend(model);
            int different = 0, targets = 0, maximum = 0, edits = 0;
            // Compare in the transformed frame; rotating the result must not lose contour metadata.
            for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
                int row = switch (turn) { case 1 -> x; case 2 -> height - z - 1; default -> width - x - 1; };
                int col = switch (turn) { case 1 -> height - z - 1; case 2 -> width - x - 1; default -> z; };
                int delta = Math.abs(floor(normal, z, x) - floor(model, row, col));
                if (delta > 0) different++;
                if (normal.tile().contourBank(z, x) != model.tile().contourBank(row, col)) targets++;
                maximum = Math.max(maximum, delta);
                if (floor(model, row, col) != model.ground()[row][col] && model.tile().waterY[row][col] == NONE) edits++;
            }
            controls.put("degrees" + turn * 90,
                    Map.of("differentColumns", different, "differentTargets", targets, "maxDifference", maximum, "editedDryColumns", edits));
        }
        var reflected = reflect(routed);
        blend(reflected);
        int differences = 0, targetChanges = 0, max = 0;
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            int row = height - z - 1, delta = Math.abs(floor(normal, z, x) - floor(reflected, row, x));
            if (delta > 0) differences++;
            if (normal.tile().contourBank(z, x) != reflected.tile().contourBank(row, x)) targetChanges++;
            max = Math.max(max, delta);
        }
        controls.put("reflection", Map.of("differentColumns", differences, "differentTargets", targetChanges, "maxDifference", max));
        return controls;
    }

    private static Input diagonal() {
        int size = 96;
        var tile = new OrogenyWaterTile(-48, -48, size, size);
        short[][] ground = new short[size][size];
        for (int x = 0; x < size; x++) {
            int bend = (int) Math.round(4 * Math.sin(x / 11.0));
            int center = 8 + x + bend;
            int downhill = 8 + x + 1 + (int) Math.round(4 * Math.sin((x + 1) / 11.0));
            int water = 88 - x / 14;
            for (int z = 0; z < size; z++) {
                int distance = Math.abs(z - center);
                int relief = distance <= 2 ? 0 : Math.min(6, distance - 3);
                if (x % 17 < 5 && z > center) relief -= 2;
                ground[z][x] = (short) (water + relief);
                if (x < 7 || x >= 78 || distance > 2) continue;
                tile.waterY[z][x] = (short) water;
                tile.surfaceY[z][x] = (short) (water - 3);
                tile.downstreamX[z][x] = 1;
                tile.downstreamZ[z][x] = (byte) Integer.signum(downhill - center);
                tile.channelWidth[z][x] = 5;
                tile.channelOffset[z][x] = distance / 2.5f;
            }
        }
        return new Input(tile, ground);
    }

    private static Input longSlope(int y, boolean mountain) {
        int side = 2 * OrogenySpillPolicy.CONTOUR_HALO + 64;
        var tile = new OrogenyWaterTile(-side / 2, -side / 2, side, side);
        short[][] ground = new short[side][side];
        for (int x = 0; x < side; x++) {
            int center = side / 2 + (int) Math.round(8 * Math.sin(x * .039));
            int next = side / 2 + (int) Math.round(8 * Math.sin((x + 1) * .039));
            int water = y - (mountain ? x / 10 : x / 38);
            for (int z = 0; z < side; z++) {
                int distance = Math.abs(z - center);
                ground[z][x] = (short) (water + (mountain ? Math.min(20, 4 * distance)
                        : Math.min(7, Math.max(0, distance - 2)) - (x % 28 >= 12 && x % 28 < 18 ? 2 : 0)));
                if (distance > 2) continue;
                tile.waterY[z][x] = (short) water;
                tile.surfaceY[z][x] = (short) (water - 3);
                tile.downstreamX[z][x] = 1;
                tile.downstreamZ[z][x] = (byte) (next - center);
                tile.channelWidth[z][x] = 5;
                tile.channelOffset[z][x] = distance / 2.5f;
            }
        }
        return new Input(tile, ground);
    }

    private static Map<String, Object> tilesAndProtection() {
        var input = longSlope(90, false);
        var whole = crop(input, 0, 0, input.tile().width, input.tile().height);
        blend(whole);
        int halo = OrogenySpillPolicy.CONTOUR_HALO;
        int difference = 0, targets = 0, max = 0, edits = 0;
        for (int z0 : new int[]{halo + 16, halo + 32}) for (int x0 : new int[]{halo + 16, halo + 32}) {
            var fresh = crop(input, x0 - halo, z0 - halo, 2 * halo + 16, 2 * halo + 16);
            blend(fresh);
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int delta = Math.abs(floor(whole, z + z0, x + x0) - floor(fresh, z + halo, x + halo));
                if (delta > 0) difference++;
                if (whole.tile().contourBank(z + z0, x + x0) != fresh.tile().contourBank(z + halo, x + halo)) targets++;
                max = Math.max(max, delta);
                if (fresh.tile().waterY[z + halo][x + halo] == NONE
                        && floor(fresh, z + halo, x + halo) != fresh.ground()[z + halo][x + halo]) edits++;
            }
        }
        var mountain = longSlope(260, true);
        var ungraded = crop(mountain, 0, 0, mountain.tile().width, mountain.tile().height);
        blend(mountain);
        var alpine = compare(ungraded, mountain);

        var protectedReach = routed(new RouteExperiment.Terrain(RouteExperiment.SITES[0], 0));
        var tile = protectedReach.tile();
        int flags = 0;
        for (int z = 0; z < H; z++) for (int x = 0; x < W; x++) {
            if (x >= 60 && x < 68) tile.isLake[z][x] = true;
            if (x >= 68 && x < 76) tile.nearMouth[z][x] = true;
            if (x >= 76 && x < 84) tile.coastalLink[z][x] = true;
            if (protectedAt(tile, z, x)) flags++;
        }
        blend(protectedReach);
        var coast = smallShore(62);
        var coastBefore = crop(coast, 0, 0, coast.tile().width, coast.tile().height);
        blend(coast);
        var fallback = smallShore(80);
        blend(fallback);
        int[] walls = drySeals(fallback);
        return Map.of("seam", Map.of("halo", halo, "comparedColumns", 4 * 16 * 16, "differentColumns", difference,
                        "differentTargets", targets, "maxDifference", max, "editedDryColumns", edits), "mountain", alpine,
                "protected", Map.of("columns", flags, "changed", 0), "seaLevel", compare(coastBefore, coast),
                "deepBankFallback", Map.of("sealBlocks", walls[0], "sealedColumns", walls[1], "maximum", walls[2]));
    }

    private static Input smallShore(int water) {
        int width = 24, height = 16;
        var tile = new OrogenyWaterTile(-12, -8, width, height);
        short[][] ground = new short[height][width];
        for (short[] row : ground) Arrays.fill(row, (short) water);
        for (int x = 0; x < width; x++) for (int z = 6; z <= 9; z++) {
            tile.waterY[z][x] = (short) water;
            tile.surfaceY[z][x] = (short) (water - 3);
            tile.downstreamX[z][x] = 1;
            tile.channelWidth[z][x] = 4;
        }
        ground[10][12] = (short) (water - 6);
        return new Input(tile, ground);
    }

    public static void main(String[] args) throws Exception {
        var rows = new ArrayList<Map<String, Object>>();
        var live = new ArrayList<Map<String, Object>>();
        boolean runLive = args.length > 1 && args[1].equals("live");
        for (var site : RouteExperiment.SITES) {
            for (int phase = 0; phase < 3; phase++) {
                var terrain = new RouteExperiment.Terrain(site, phase);
                var check = trial(terrain, phase);
                rows.add(check.measurements());
                if (runLive) live.add(liveTrial(terrain, phase, check.experimental()));
            }
            if (!site.id().equals("flat")) {
                for (int phase = 3; phase <= 8; phase++) {
                    var terrain = EdgeHoldout.build(site, phase);
                    var check = trial(terrain, phase);
                    rows.add(check.measurements());
                    if (runLive) live.add(liveTrial(terrain, phase, check.experimental()));
                }
            }
        }
        var orientations = Map.of("eastbound", orientations(routed(new RouteExperiment.Terrain(RouteExperiment.SITES[0], 0))),
                                  "diagonal", orientations(diagonal()));
        var results = Map.of("trials", rows, "live", live, "orientations", orientations, "controls", tilesAndProtection());
        Files.writeString(Path.of(args[0]), new GsonBuilder().serializeNulls().create().toJson(results), StandardCharsets.UTF_8);
    }
}
