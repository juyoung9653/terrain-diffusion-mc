package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LaplacianUtils;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static com.github.xandergos.terraindiffusionmc.world.FastLocateSearch.Point;

/** Job-local ordering of exact terrain reads. Nothing in this atlas is a biome observation. */
final class NaturalLocateSurvey {
    private static final int BANDS = 8;
    // WorldPipeline.computeClimate: one full 15x15 lapse window at each of
    // the four coarse cell centres used for temperature interpolation.
    private static final int LAPSE_WINDOW = 15;
    static final int LAPSE_HALO = LAPSE_WINDOW / 2;
    private final Site[][] representatives;
    private final LinkedHashMap<Point, Site> candidates = new LinkedHashMap<>();
    private final int[] attempts;
    private final java.util.Map<Holder<Biome>, Integer> slots = new java.util.HashMap<>();
    private final java.util.Map<Integer, Short> shores = new java.util.HashMap<>();
    private final Integer frozenSlot;
    private final BroadEcologyClimate climate;
    private final boolean independent;
    private final int naturalProfile;
    private final int excludeInner;
    private float minSeaEstimate = Float.POSITIVE_INFINITY, minNativeWater = Float.POSITIVE_INFINITY;

    private final class Site {
        final Point tile;
        boolean coastalPocket;
        final float[] quality = new float[slots.size()];
        Site(Point tile) { this.tile = tile; }
        void suggest(Holder<Biome> holder, double strength) {
            Integer id = slots.get(holder);
            if (id != null && strength > quality[id]) quality[id] = (float) strength;
        }
    }

    /** Never issue an unbounded rectangle or classify at block resolution. */
    static boolean fits(int radius, int cell) {
        return radius >= 2048 && Math.ceilDiv(2L * radius + 1, cell) <= 128;
    }

    NaturalLocateSurvey(TerrainDiffusionBiomeSource source, Set<Holder<Biome>> palette, int[] caveHeights,
                        BroadEcologyClimate climate, FloatTensor raw, int cx0, int cz0, int w, int h,
                        int cell, Point center, int radius, int tileSize, long round, int excludeInner, BooleanSupplier live) {
        this.climate = climate;
        this.independent = source.independentBiomes();
        this.naturalProfile = source.naturalTerrainProfile();
        this.excludeInner = excludeInner;
        palette.stream().sorted(java.util.Comparator.comparing(holder -> holder.unwrapKey().orElseThrow().location()))
                .forEach(holder -> slots.put(holder, slots.size()));
        representatives = new Site[slots.size()][BANDS * BANDS]; attempts = new int[slots.size()];
        var frozen = source.locateFrozenOcean();
        frozenSlot = slots.get(frozen);
        float[][] seaBase = frozenSlot == null || independent ? null : seaLevelField(raw.data, w, h);
        if (seaBase != null) {
            // Include every interpolation vertex over the requested square, not just
            // the water-looking lattice points. This is a floor for sea-level climate,
            // NOT for final coastal temperature (upsampling can mix in colder land).
            int x1 = seaIndex(center.x() - radius, cell, cx0), x2 = seaIndex(center.x() + radius, cell, cx0) + 1;
            int z1 = seaIndex(center.z() - radius, cell, cz0), z2 = seaIndex(center.z() + radius, cell, cz0) + 1;
            for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++)
                minSeaEstimate = Math.min(minSeaEstimate, seaBase[z][x]);
        }
        boolean onlyFrozen = frozenSlot != null && slots.size() == 1;
        boolean needCaves = palette.stream().anyMatch(source::fastLocateIsCave);
        var coldCoasts = new Site[BANDS * BANDS];
        int span = 2 * radius + 1, x0 = center.x() - radius, z0 = center.z() - radius;
        int count = Math.min(160, Math.max(1, Math.ceilDiv(span, Math.max(tileSize, cell / 3))));
        // Offset the stratified lattice on subsequent calls without storing thousands of coordinates.
        double shiftX = ((round * 37 + 32) & 63) / 64., shiftZ = ((round * 23 + 32) & 63) / 64.;
        for (int row = 0; row < count && live.getAsBoolean(); row++) for (int col = 0; col < count; col++) {
            int x = x0 + (int)((col + shiftX) * span / count), z = z0 + (int)((row + shiftZ) * span / count);
            if (insideExcludedSquare(x, z, center)) continue;
            var tile = new Point(x, z).tile(tileSize);
            double gx = (x + .5) / cell - .5 - cx0, gz = (z + .5) / cell - .5 - cz0;
            float mean = interpolate(raw.data, w, h, 0, gx, gz), p5 = interpolate(raw.data, w, h, 1, gx, gz);
            float relief = Math.max(0, mean - p5);
            // Broad climate clips the sea to zero for lapse correction. Use signed coarse
            // elevation separately: a hot patch of open sea is a poor tropical forest site.
            float landChance = (float)Math.clamp(.5 + mean / Math.max(30., relief * 1.5), .015, 1);
            var site = new Site(tile);
            int sector = (row * BANDS / count) * BANDS + col * BANDS / count;
            if (frozenSlot != null && (mean < 0 || p5 < 12)) {
                // At sea tempReal = tBase. Raw mountain temperature can be much
                // colder and is not a forecast for water below that mountain.
                float temp = independent ? waterTemperature(x, z)
                        : sampleSeaLevel(seaBase, gx-LAPSE_HALO, gz-LAPSE_HALO);
                site.coastalPocket = mean >= 0;
                double water = mean < 0 ? .65 + .35 * (1-landChance) : (p5 < 0 ? .35 : .12) / (1+mean/200);
                if (independent && mean < -200) water *= .06;
                site.suggest(frozen, water * Math.exp(-.25 * Math.clamp(temp+(independent ? 2 : 5), -6, 40)));
                if (mean >= 0 && (coldCoasts[sector] == null || site.quality[frozenSlot] > coldCoasts[sector].quality[frozenSlot]))
                    coldCoasts[sector] = site;
            }
            if (onlyFrozen) {
                represent(site, sector);
                continue;
            }
            var v = climate.sample(x, z);
            float land = Math.max(0, mean);
            var base = EcologyClassifier.select(x, z, land, 0, false,
                    v.temperature(), v.precipitation(), v.elevation(), independent).sample();
            site.suggest(source.locateLandHint(base.biomeId(), x, z), landChance);
            // Local relief and valley geometry are unknown. Ask the same classifier for
            // plausible alternatives, never promote hypothetical habitat to an exact hit.
            var steep = EcologyClassifier.select(x, z, land + relief, .9f, false,
                    v.temperature(), v.precipitation(), v.elevation(), independent).sample();
            if (steep.biomeId() != base.biomeId()) site.suggest(source.locateLandHint(steep.biomeId(), x, z),
                    landChance * (.04 + .65 * relief / (400 + relief)));
            for (float valley : new float[]{.45f, 1f}) {
                float wet = WetlandEcology.wetness(base.temperature(), base.moisture(), valley);
                int id = WetlandEcology.biomeId(base.biomeId(), new EcologyClassifier.Sample(base.biomeId(),
                        base.treeCover(), base.temperature(), base.moisture(), 0, wet, 0));
                if (id != base.biomeId()) site.suggest(source.locateLandHint(id,x,z), landChance * (.12 + .20 / (1 + relief / 120)));
            }
            float coastTemperature = independent ? waterTemperature(x, z) : base.temperature();
            float marine = WetlandEcology.marineInfluence(0, 0, coastTemperature, base.moisture(), 24, .25f, 0);
            int shore = WetlandEcology.biomeId(base.biomeId(), new EcologyClassifier.Sample(base.biomeId(),
                    base.treeCover(), base.temperature(), base.moisture(), 0, 0, marine));
            if (shore != base.biomeId()) site.suggest(source.locateLandHint(shore,x,z),
                    .65 * marine / (1 + Math.abs(mean - 4) / 20 + Math.abs(p5 + 10) / 150));
            if (mean < 0 || p5 < 0) {
                short id = independent ? ShoreClassifier.ocean(Math.min(-1,mean), coastTemperature)
                        : EcologyClassifier.select(x,z,Math.min(-1,mean),0,false,v.temperature(),v.precipitation(),v.elevation()).terrainBiomeId();
                var ocean = source.locateMarineHint(id,v.temperature());
                if (!ocean.equals(frozen)) site.suggest(ocean, Math.max(.08,1-landChance));
            }
            double coast = .75 / (1 + Math.abs(mean) / 15 + Math.abs(p5+10) / 160);
            for (float rock : new float[]{.06f,.23f,.4f}) {
                short id = ShoreClassifier.selectForProfile(x,z,1,rock,coastTemperature,base.moisture(),1,.6f,rock,independent,naturalProfile);
                if (id == 0) continue;
                if (id == ShoreClassifier.SHINGLE) id = ShoreClassifier.BEACH;
                var holder = source.locateMarineHint(id,coastTemperature);
                if (slots.containsKey(holder)) shores.put(slots.get(holder),id);
                site.suggest(holder, coast);
            }
            if (needCaves && mean > 0) {
                short metres = (short)Math.min(Short.MAX_VALUE,mean);
                int surface = source.terrainBoundaryY(metres);
                for (int y : caveHeights) site.suggest(source.locateCaveHint(tile.x(),y,tile.z(),surface,base,metres), .32 * landChance);
                if (independent) site.suggest(source.locateCaveHint(tile.x(),(surface - 29) & ~3,tile.z(),
                        surface,base,metres), .32 * landChance);
            }
            represent(site, sector);
        }
        for (var band : representatives) for (var site : band) if (site != null) candidates.putIfAbsent(site.tile, site);
        for (var site : coldCoasts) if (site != null) candidates.putIfAbsent(site.tile, site);
    }

    private static int seaIndex(int block, int cell, int raw0) {
        return (int) Math.floor((block + .5) / cell - .5) - raw0 - LAPSE_HALO;
    }

    private float waterTemperature(int x, int z) {
        var v = climate.sample(x, z);
        return EcologyClassifier.independentTemperature(0, v.temperature(), v.precipitation(), v.elevation());
    }

    private boolean insideExcludedSquare(int x, int z, Point center) {
        return excludeInner != 0 && Math.max(Math.abs(x - center.x()), Math.abs(z - center.z())) <= excludeInner;
    }

    private void represent(Site site, int sector) {
        for (int id = 0; id < attempts.length; id++) if (site.quality[id] > 0) {
            var best = representatives[id][sector];
            if (best == null || site.quality[id] > best.quality[id]) representatives[id][sector] = site;
        }
    }

    /** Compute only the sea-level plane for this bounded locate rectangle. The
     * cropped first result represents coarse cell (cx0+7,cz0+7). Input has a
     * regression halo outside the existing interpolation halo, never edge replication. */
    private static float[][] seaLevelField(float[] raw, int w, int h) {
        int plane = w*h;
        float[][] temp = new float[h][w], land = new float[h][w];
        for (int z=0; z<h; z++) for (int x=0; x<w; x++) {
            int i=z*w+x;
            float weight=raw[6*plane+i];
            if (weight<=1e-6f) continue;
            temp[z][x]=raw[2*plane+i]/weight;
            float root=Math.max(0,raw[i]/weight);
            land[z][x]=root*root;
        }
        return LaplacianUtils.localBaselineTemperature(temp,land,LAPSE_WINDOW,.02f)[0];
    }

    private static float sampleSeaLevel(float[][] base, double x, double z) {
        int ix=(int)Math.floor(x), iz=(int)Math.floor(z);
        float fx=(float)(x-ix), fz=(float)(z-iz);
        return (1-fz)*((1-fx)*base[iz][ix]+fx*base[iz][ix+1])
                + fz*((1-fx)*base[iz+1][ix]+fx*base[iz+1][ix+1]);
    }

    /** Signed-root elevation channels 0 (mean) and 1 (p5). */
    private static float interpolate(float[] raw, int w, int h, int channel, double x, double z) {
        int ix = (int)Math.floor(x), iz = (int)Math.floor(z), plane = w * h;
        double sum = 0;
        for (int dz = 0; dz <= 1; dz++) for (int dx = 0; dx <= 1; dx++) {
            int n = (iz + dz) * w + ix + dx;
            float weight = raw[6 * plane + n];
            float root = weight > 1e-6f ? raw[channel * plane + n] / weight : 0;
            float value = root * Math.abs(root);
            sum += (dx == 0 ? 1 - (x - ix) : x - ix) * (dz == 0 ? 1 - (z - iz) : z - iz) * value;
        }
        return (float)sum;
    }

    record Plan(Point tile, short shore, boolean frozen) { }

    Plan take(Set<Holder<Biome>> missing, Set<Point> visited, boolean preferColdPocket) {
        boolean[] pending = new boolean[slots.size()];
        for (var h : missing) { var slot = slots.get(h); if (slot != null) pending[slot] = true; }
        Site best = null, pocket = null;
        double high = 0, pocketHigh = 0;
        for (var site : candidates.values()) {
            if (visited.contains(site.tile)) continue;
            double gain = 0;
            for (int id = 0; id < attempts.length; id++) if (pending[id]) gain += site.quality[id] / (1 + attempts[id]);
            if (gain > high) { high = gain; best = site; }
            if (preferColdPocket && site.coastalPocket && gain > pocketHigh) { pocketHigh = gain; pocket = site; }
        }
        if (pocket != null) best = pocket;
        if (best == null) return null;
        candidates.remove(best.tile);
        double strongest = 0; int target = -1;
        for (int id = 0; id < attempts.length; id++) if (pending[id] && best.quality[id] > 0) {
            double gain = best.quality[id] / (1 + attempts[id]++);
            if (gain > strongest) { strongest = gain; target = id; }
        }
        return new Plan(best.tile,shores.getOrDefault(target,(short)0),frozenSlot != null && target == frozenSlot);
    }

    /** A shore apron can be narrower than a single tile. Refine a coarse near-zero
     * site against local native smooth-elevation sign changes, not another random tile. */
    Point refineMarine(Plan plan, int scale, Point center, int radius, int tileSize, Set<Point> visited) throws Exception {
        final int width = 128;
        int nx = Math.floorDiv(plan.tile.x(),scale)-width/2, nz = Math.floorDiv(plan.tile.z(),scale)-width/2;
        var fields = LocalTerrainProvider.getPipelineData(nz,nx,nz+width,nx+width,plan.frozen() && !independent);
        float[] e = fields[0];
        Point best = plan.tile; double score = Double.NEGATIVE_INFINITY;
        for (int z=1; z<width-1; z++) for (int x=1; x<width-1; x++) {
            int i=z*width+x;
            if (plan.frozen() ? e[i]>=0 : e[i]<0 || (e[i-1]>=0 && e[i+1]>=0 && e[i-width]>=0 && e[i+width]>=0)) continue;
            int bx=(nx+x)*scale+scale/2, bz=(nz+z)*scale+scale/2;
            if (Math.abs(bx-center.x())>radius || Math.abs(bz-center.z())>radius) continue;
            if (insideExcludedSquare(bx, bz, center)) continue;
            Point tile=new Point(bx,bz).tile(tileSize);
            if (visited.contains(tile)) continue;
            if (plan.frozen()) {
                // Native water and local temperature, including the seaward side of
                // a cold coast. Interpolation and fine noise still require an exact tile.
                if (independent && e[i] < -200) continue;
                float temp = independent ? waterTemperature(bx,bz) : fields[1][i];
                double strength = -temp;
                minNativeWater = Math.min(minNativeWater, temp);
                if (strength > score) { score = strength; best = tile; }
                continue;
            }
            var v=climate.sample(bx,bz);
            float slope=(float)Math.hypot(e[i+1]-e[i-1],e[i+width]-e[i-width])/(2*WorldPipelineModelConfig.nativeResolution());
            float moisture=v.precipitation()/(500+20*Math.max(0,v.temperature()));
            float temperature = independent ? EcologyClassifier.independentTemperature(e[i], v.temperature(),
                    v.precipitation(), v.elevation()) : v.temperature();
            short id=ShoreClassifier.selectForProfile(bx,bz,e[i],slope,temperature,moisture,2,.55f,slope,independent,naturalProfile);
            if (id == ShoreClassifier.SHINGLE) id = ShoreClassifier.BEACH;
            double strength=(id==plan.shore ? 2 : 1) / (1+Math.min(1,e[i]/50.));
            if (strength>score) { score=strength; best=tile; }
        }
        return best;
    }

    String coldWaterMinima() {
        if (independent) return "sampled shelf water=" + minimum(minNativeWater);
        return "full-square sea-level vertex floor=" + minimum(minSeaEstimate) + ", native water=" + minimum(minNativeWater);
    }

    private static String minimum(float value) {
        return Float.isFinite(value) ? Math.round(value*10)/10.0 + " C" : "not sampled";
    }
}
