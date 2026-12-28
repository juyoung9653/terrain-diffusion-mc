package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;

import java.util.Arrays;
import java.util.Locale;

import static com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier.*;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.*;
import static com.github.xandergos.terraindiffusionmc.world.ecology.SeedBlocks.*;

/** Apply the pure ecology policies to a block column. No live biome zoom or neighbour edits. */
final class SeedSurface {
    private SeedSurface() {}

    // CoastalContext's 7x7 source footprint, sampled directly instead of interpolating
    // a shifted mangrove/shore lattice that would require additional climate tiles.
    private static String coast(SeedBlocks w, int u, int v, int depth, float slope, String original) {
        short id = w.shores[v][u];
        if (depth > 6 || id <= DEEP_FROZEN || id >= 0) return original;
        int total = 0, rocks = 0, gravel = 0;
        for (int dz = -3; dz <= 3; dz++) for (int dx = -3; dx <= 3; dx++) {
            int a = u + 6*dx, b = v + 6*dz;
            if (a < 0 || b < 0 || a >= w.shores.length || b >= w.shores.length) continue;
            int weight = (4 - Math.abs(dx)) * (4 - Math.abs(dz));
            total += weight;
            if (w.shores[b][a] == STONY_SHORE) rocks += weight;
            if (w.shores[b][a] == SHINGLE) gravel += weight;
        }
        var cap = CoastalSubstrate.shelf(id, rocks / (float) total, gravel / (float) total,
                depth, slope, w.seed, w.x0 + u - w.pad, w.z0 + v - w.pad);
        return cap == CoastalSubstrate.Material.KEEP ? original : cap.name().toLowerCase(Locale.ROOT);
    }

    private record Margin(int level, int distance, boolean shared) {
        static final Margin NONE = new Margin(0, 0, false);
    }

    // Nearest planned wetland, in NaturalEcology's Manhattan order. A tie
    // between two different planes may supply mud but must not cut the divide.
    private static Margin margin(SeedBlocks w, int u, int v) {
        for (int distance = 1; distance <= 8; distance++) {
            int first = 0;
            boolean shared = false;
            for (int dx = -distance; dx <= distance; dx++) {
                int dz = distance - Math.abs(dx);
                for (int side = 1; side >= (dz == 0 ? 1 : -1); side -= 2) {
                    int a = u + dx, b = v + side*dz;
                    if (a < 0 || b < 0 || a >= w.wetland.length || b >= w.wetland.length) continue;
                    int level = w.wetland[b][a];
                    if (level == 0) continue;
                    if (first == 0) first = level;
                    else if (level != first) shared = true;
                }
            }
            if (first != 0) return new Margin(first, distance, shared);
        }
        return Margin.NONE;
    }

    private static boolean soil(String block) {
        return block != null && switch (block) {
            case "mud", "grass_block", "dirt", "coarse_dirt", "podzol" -> true;
            default -> false;
        };
    }

    private static void mud(String[] a, int j) {
        for (int d = 0; d < 3 && soil(a[j-d]); d++) a[j-d] = "mud";
    }

    private static boolean lower(String[] a, int j, int drop) {
        if (drop <= 0 || j <= drop || a[j-drop-1] == null || a[j-drop-1].equals("water")) return false;
        for (int d = 0; d <= drop; d++) if (!soil(a[j-d])) return false;
        a[j-drop] = a[j];
        Arrays.fill(a, j-drop+1, j+1, null);
        return true;
    }

    static int paint(SeedBlocks w, int i, String[] a, RockColumn beds, Hillslope slope) {
        var c = w.cells[i];
        var s = c.climate();
        int y = c.ground(), j = y - LOW, u = i%w.n + w.pad, v = i/w.n + w.pad;
        int x = w.x0 + i%w.n, z = w.z0 + i/w.n;
        int elevation = w.heights[v][u];
        short shore = w.shores[v][u];
        int local = w.wetland[v][u];
        boolean swamp = c.owner() == 21 || c.owner() == 22;
        boolean wetBed = c.water() != DRY && (swamp || local == c.water() + 1);
        // A filled bank can stand above a planned water table even though
        // the final channel has no water in this column (modeledWetlandWater).
        if (wetBed || local > 0 && c.water() == DRY && y >= local-1) {
            mud(a, j);
            return y;
        }
        if (c.kind().equals("lake") || c.kind().equals("river")
                || c.kind().equals("lake_bank") && y > c.original()) return y;
        if (shore != 0 || c.water() != DRY || s.biomeId() == 0) {
            a[j] = coast(w, u, v, Math.max(0, c.water()-y), s.slope(), a[j]);
            return y;
        }
        // Gravel and rock are stable. Sand and coarse dirt can still receive
        // the land palette after the river writer, just as in EcoSurfaceFeature.
        if (!soil(a[j]) && !a[j].equals("sand")) return y;
        var margin = local == 0 ? margin(w, u, v) : Margin.NONE;
        if (!margin.shared && margin.level > 63 && margin.distance <= 4) {
            int target = freshwaterWetlandShoreTop(y, margin.level, margin.distance,
                    s.marineInfluence(), s.slope(), broadPatch(w.seed, x, z, 5));
            // A lowered cap retains its previous skin. The worldgen heightmap
            // still points to the old surface, with air instead of water above.
            if (lower(a, j, y-target)) return target;
        }
        var ice = GlacialSurface.column(s, c.retention(), elevation, w.seed, x, z, 1);
        if (ice.thickness() > 0) {
            for (int d = 0; d < ice.thickness(); d++)
                a[j-d] = d < ice.cut() ? null : ice.cap() == GlacialSurface.Cap.MORAINE ? "gravel"
                        : d == 0 && ice.cap() == GlacialSurface.Cap.FIRN ? "snow_block"
                        : d >= 3 || ice.cut() > 0 ? "blue_ice" : "packed_ice";
            return y - ice.cut();
        }
        var material = surfaceMaterial(s.temperature(), s.moisture(), s.slope(), s.treeCover(),
                elevation, w.seed, x, z, 1);
        var wet = WetlandEcology.weights(s);
        int nearby = local > 0 ? local : swamp || wetlandSedimentCore(wet.freshwaterSwamp(), wet.mangrove(),
                s.wetness(), s.slope()) ? margin.level : 0;
        boolean mineral = a[j].equals("sand");
        if (material == SurfaceMaterial.SAND) {
            for (int d = 0; d < 3 && (soil(a[j-d]) || "sand".equals(a[j-d])); d++) a[j-d] = "sand";
            return y;
        }
        if (!mineral && plannedWetlandMargin(y, nearby) == PlannedWetlandMargin.MUD) {
            mud(a, j);
            return y;
        }
        boolean upland = !swamp && s.biomeId() != 20 && nearby == 0;
        if (upland && material == SurfaceMaterial.GRASS && wet.total() < .05f) {
            var stand = StandClimate.at(s, elevation, slope, w.seed, x, z, 1);
            if (stand != null) {
                material = stand.soil(material);
                if (stand.clearing() <= .5f)
                    material = warmForestFloor(material, s, stand.patch(), w.seed, x, z, 1);
            }
        }
        a[j] = material == SurfaceMaterial.GRASS ? "grass_block" : material.name().toLowerCase(Locale.ROOT);
        if (!upland || mineral || beds == null || y != c.original() || y <= 63
                || s.wetness() > .15f || s.marineInfluence() > .15f) return y;
        return weather(w, i, a, beds, slope);
    }

    // WeatheredSurface's profile-6 soil/contact decisions on unobstructed dry ground.
    private static int weather(SeedBlocks w, int i, String[] a, RockColumn beds, Hillslope slope) {
        var c = w.cells[i];
        var s = c.climate();
        int y = c.ground(), j = y - LOW, x = w.x0 + i%w.n, z = w.z0 + i/w.n;
        var cliff = w.cliffs[i];
        float hardness = beds.regionalStrength(y);
        float patch = broadPatch(w.seed ^ 0x534150524F4CL, x, z, 10);
        int depth = cliff.weatheredDepth(s.slope(), s.temperature(), s.moisture(), hardness, patch,
                Hillslope.soilDepth(s, hardness, patch));
        var soil = SlopeDeposits.soil(s, c.trace(), depth, hardness, patch);
        boolean face = soil.depth() == 0, talus = cliff.talus(patch);
        if (s.moisture() < .30f && !face && !talus) return y;
        float sorting = talus ? SlopeDeposits.sorting(cliff, c.trace(), hardness) : 0;
        int debris = talus ? Math.min(MAX-y, slope.debris(s, w.seed, x, z, false, sorting).height()) : 0;
        boolean thin = a[j].equals("stone") && !face && !talus
                && CliffProfile.retainsSoil(s.biomeId(), s.slope(), s.temperature(), s.moisture(), patch);
        depth = thin ? 1 : face || talus || a[j].equals("stone") || a[j].equals("gravel") ? 0 : soil.depth();
        if (thin) a[j] = "coarse_dirt";
        else if (depth > 0 && soil.top() != SlopeDeposits.Layer.KEEP)
            a[j] = soil.top() == SlopeDeposits.Layer.GRAVEL ? "gravel" : "coarse_dirt";
        for (int d = 1; d <= Math.max(face ? 4 : 3, depth); d++) {
            if (d >= depth) a[j-d] = rock(beds, y-d);
            else if (d == depth-1) a[j-d] = switch (soil.base()) {
                case CLAY -> "clay";
                case COARSE -> "coarse_dirt";
                default -> "dirt";
            };
            else a[j-d] = "dirt";
        }
        if (depth == 0 && (face || talus || !a[j].equals("gravel"))) {
            String fragment = talus ? rock(new RockColumn(w.seed, x + cliff.sourceX(), z + cliff.sourceZ(),
                    1, METRES, LOW, true), cliff.sourceY()) : rock(beds, y);
            a[j] = talus && debris == 0 && sorting < .28f + .38f * patch ? "gravel" : fragment;
            if (talus && s.temperature() > 3 && s.moisture() > .9f && patch > .78f)
                a[j] = "mossy_cobblestone";
            Arrays.fill(a, j+1, j+1+debris, fragment);
        }
        return y + debris;
    }
}
