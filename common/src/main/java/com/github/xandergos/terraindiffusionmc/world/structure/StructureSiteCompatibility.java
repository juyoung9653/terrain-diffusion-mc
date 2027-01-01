package com.github.xandergos.terraindiffusionmc.world.structure;

/** Bounded site checks for structures with special native height requirements. */
public final class StructureSiteCompatibility {
    private static final String BETTER_OCEAN_MONUMENT = "betteroceanmonuments:ocean_monument";
    private StructureSiteCompatibility() { }

    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public Bounds {
            if (maxX < minX || maxY < minY || maxZ < minZ) throw new IllegalArgumentException("Inverted structure bounds");
        }
        public long columnCount() { return ((long)maxX - minX + 1L) * ((long)maxZ - minZ + 1L); }
    }
    /** Heights use the same first-occupied conventions as native worldgen heightmaps. */
    public record Heights(int oceanFloor, int worldSurface) { }
    @FunctionalInterface public interface HeightLookup { Heights at(int x, int z); }
    public record Result(boolean accepted, boolean applicable, int sampledColumns, String reason) { }

    public static boolean appliesTo(String structureId) {
        return BETTER_OCEAN_MONUMENT.equals(structureId) || "zens_better_ocean_monuments:monument".equals(structureId);
    }

    /** Extra decoration phases used by ground jigsaws. Keep pre-8 starts on their saved plan. */
    public static boolean extraGroundStep(int version, String id, String step, String adjustment) {
        return version>=8 && (step.equals("FLUID_SPRINGS") || step.equals("RAW_GENERATION"))
                && (adjustment.equals("BEARD_THIN") || adjustment.equals("BEARD_BOX"))
                && !appliesTo(id) && !needsWaterCheck(id);
    }

    public static int towerHeight(String id) {
        return switch(id) {
            case "terralith:mage_tower_autumn" -> 243;
            case "terralith:mage_tower_spring" -> 224;
            case "terralith:mage_tower_summer" -> 194;
            case "terralith:mage_tower_winter" -> 264;
            default -> 0;
        };
    }

    public static boolean needsWaterCheck(String id) {
        return switch(id) {
            case "hopo:underwater/underwater_city","cataclysm:sunken_city","towns_and_towers:village_ocean",
                    "towns_and_towers:pillager_outpost_ocean","farmers_structures:sushis","terralith:spire" -> true;
            default -> false;
        };
    }

    /**
     * Every footprint column must be deep water: its floor may not exceed the
     * lowest structure Y plus allowed cut, and its surface stays at sea level.
     */
    public static Result check(String structureId, Bounds bounds, int maxCutBlocks,
                               int maxTerrainSamples, int seaLevel, HeightLookup heights) {
        if (!appliesTo(structureId) && !needsWaterCheck(structureId)) return new Result(true,false,0,"not applicable");
        if (maxCutBlocks < 0 || maxTerrainSamples < 0) throw new IllegalArgumentException("Negative site compatibility budget");
        long columns = bounds.columnCount();
        if (columns > maxTerrainSamples) return new Result(false, true, 0, "sample budget " + columns + ">" + maxTerrainSamples);
        boolean river=structureId.equals("farmers_structures:sushis");
        boolean ice=structureId.equals("terralith:spire");
        // TD reports the same ocean biome at a shallow shore and out at sea.
        int floorLimit=appliesTo(structureId) ? Math.addExact(bounds.minY(),maxCutBlocks) : seaLevel-20;
        int sampled = 0;
        for (long rawX = bounds.minX(); rawX <= bounds.maxX(); rawX++) for (long rawZ = bounds.minZ(); rawZ <= bounds.maxZ(); rawZ++) {
            int x = (int)rawX, z = (int)rawZ;
            Heights column = heights.at(x, z);
            sampled++;
            if (column == null) return new Result(false, true, sampled, "missing height sample at " + x + "," + z);
            if (ice) {
                // The lower two ice layers must reach solid ground, without burying the upper spire.
                if (column.oceanFloor()<bounds.minY() || column.worldSurface()>seaLevel+8)
                    return new Result(false,true,sampled,"ice base outside support at "+x+","+z);
                continue;
            }
            if (river) {
                // The pier has 17-block legs below its deck. Do not strand it on a dry riverbank.
                if (column.oceanFloor()<bounds.minY() || column.oceanFloor()>=column.worldSurface()
                        || Math.abs((long)column.worldSurface()-seaLevel)>1)
                    return new Result(false,true,sampled,"river pier outside water at "+x+","+z);
                continue;
            }
            if (column.oceanFloor() > floorLimit)
                return new Result(false, true, sampled, "shallow floor at " + x + "," + z + " floor=" + column.oceanFloor() + " limit=" + floorLimit);
            if (column.oceanFloor() >= column.worldSurface())
                return new Result(false, true, sampled, "no water column at " + x + "," + z);
            if (Math.abs((long)column.worldSurface() - seaLevel) > 1L)
                return new Result(false, true, sampled, "water surface away from sea level at " + x + "," + z + " surface=" + column.worldSurface() + " sea=" + seaLevel);
        }
        return new Result(true, true, sampled, "continuous deep water");
    }
}
