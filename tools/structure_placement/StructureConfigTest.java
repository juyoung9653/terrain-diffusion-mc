import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Document;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Override;
import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import java.nio.file.Files;
import java.nio.file.Path;

public final class StructureConfigTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void invalid(Document d) {
        try { StructurePlacementConfig.validate(d); throw new AssertionError("invalid config accepted"); }
        catch (IllegalArgumentException expected) { }
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of(args[0]), "config-test-");
        PlatformPaths.configure(root.resolve("config"), root);
        Document d = new Document();
        d.global.minGapBlocks = 120;
        Override mod = new Override(); mod.minGapBlocks = 180; mod.maxCutBlocks = 1;
        d.namespaces.put("test", mod);
        Override structure = new Override(); structure.minGapBlocks = 240;
        d.structures.put("test:village", structure);
        var snapshot = StructurePlacementConfig.validate(d);
        for (String id : new String[]{"minecraft:ancient_city", "villages_unbound:village_jungle",
                "terralith:fortified_desert_village", "mtr:stronghold"})
            check(snapshot.resolve(id).reservationRadiusBlocks() == 135 && snapshot.resolve(id).minGapBlocks() == 120,
                    "large start inherits gap but gets reference-safe radius: " + id);
        for (String variant : "acacia desert dripstone ice jungle lush mesa mushroom oak overgrown red_desert spruce spruce_snowy".split(" "))
            check(snapshot.resolve("bettermineshafts:mineshaft_" + variant).reservationRadiusBlocks() == 135,
                    "installed mineshaft radius: " + variant);
        for (String id : new String[]{"minecraft:village_plains", "minecraft:stronghold",
                "bettermineshafts:mineshaft_custom", "other:mineshaft_mushroom"})
            check(snapshot.resolve(id).reservationRadiusBlocks() == 112, "unchanged unrelated radius: " + id);
        String mine = "bettermineshafts:mineshaft_mushroom";
        Document radii = snapshot.document();
        Override mineMod = new Override(); mineMod.minGapBlocks = 210;
        Override mineId = new Override(); mineId.maxCutBlocks = 2;
        radii.namespaces.put("bettermineshafts", mineMod);
        radii.structures.put(mine, mineId);
        var partialMine = StructurePlacementConfig.validate(radii).resolve(mine);
        check(partialMine.reservationRadiusBlocks() == 135 && partialMine.minGapBlocks() == 210
                && partialMine.maxCutBlocks() == 2, "partial scopes keep all non-radius settings");
        radii.global.reservationRadiusBlocks = 112;
        check(StructurePlacementConfig.validate(radii).resolve(mine).reservationRadiusBlocks() == 112,
                "explicit old global radius wins even at the historical default");
        radii.global.reservationRadiusBlocks = null;
        mineMod.reservationRadiusBlocks = 125;
        check(StructurePlacementConfig.validate(radii).resolve(mine).reservationRadiusBlocks() == 125,
                "explicit namespace radius wins");
        mineId.reservationRadiusBlocks = 117;
        check(StructurePlacementConfig.validate(radii).resolve(mine).reservationRadiusBlocks() == 117,
                "explicit structure radius wins");
        check(snapshot.global().maxCutBlocks() == 3 && snapshot.global().maxFillBlocks() == 4,
                "new worlds allow the bounded three-cut/four-fill default");
        Override legacyTerrain = new Override();
        legacyTerrain.maxCutBlocks = 2;
        legacyTerrain.maxFillBlocks = 3;
        d.structures.put("legacy:house", legacyTerrain);
        var legacyPolicy = StructurePlacementConfig.validate(d).resolve("legacy:house");
        check(legacyPolicy.maxCutBlocks() == 2 && legacyPolicy.maxFillBlocks() == 3,
                "explicit saved-world terrain bounds override new defaults");
        d.structures.remove("legacy:house");
        for (String id : new String[]{"minecraft:ruined_portal", "minecraft:ruined_portal_desert",
                "minecraft:ruined_portal_jungle", "minecraft:ruined_portal_mountain",
                "minecraft:ruined_portal_nether", "minecraft:ruined_portal_ocean",
                "minecraft:ruined_portal_swamp","zens_better_ruined_portals:ruined_portal_buried",
                "zens_better_ruined_portals:ruined_portal_frozen","zens_better_ruined_portals:ruined_portal_ocean"})
            check(snapshot.resolve(id).spacingMultiplier() == 2.0,
                    "every vanilla ruined portal defaults to double spacing: " + id);
        check(snapshot.resolve("minecraft:village_plains").spacingMultiplier() == 1.0,
                "ruined-portal default leaves other structures unchanged");
        Override portalOverride = new Override(); portalOverride.spacingMultiplier = 1.0;
        d.structures.put("minecraft:ruined_portal", portalOverride);
        check(StructurePlacementConfig.validate(d).resolve("minecraft:ruined_portal").spacingMultiplier() == 1.0,
                "explicit ruined-portal setting overrides the default");
        d.structures.remove("minecraft:ruined_portal");
        Override portalPartial = new Override(); portalPartial.surfaceMode = StructurePlacementConfig.SurfaceMode.PRESERVE;
        d.structures.put("minecraft:ruined_portal", portalPartial);
        var partialPortal = StructurePlacementConfig.validate(d).resolve("minecraft:ruined_portal");
        check(partialPortal.spacingMultiplier() == 2.0 && partialPortal.surfaceMode() == StructurePlacementConfig.SurfaceMode.PRESERVE,
                "partial ruined-portal override retains its setting and inherits double spacing");
        d.structures.remove("minecraft:ruined_portal");
        check(!snapshot.villages().enabled() && snapshot.villages().targetMeanNearestNeighborBlocks()==500
                && snapshot.villages().basicSharePercent()==70, "legacy config leaves unified villages disabled");
        d.villageDistribution.enabled=true;
        d.villageDistribution.basicSharePercent=101; invalid(d); d.villageDistribution.basicSharePercent=70;
        d.villageDistribution.targetMeanNearestNeighborBlocks=255; invalid(d); d.villageDistribution.targetMeanNearestNeighborBlocks=500;
        check(snapshot.villages().algorithmVersion()==2,"new defaults use expanded candidate search");
        d.villageDistribution.algorithmVersion=1;
        check(StructurePlacementConfig.validate(d).villages().algorithmVersion()==1,"legacy algorithm remains supported");
        d.villageDistribution.algorithmVersion=3; invalid(d); d.villageDistribution.algorithmVersion=2;
        check(!snapshot.villages().enabled(), "village snapshot detached from UI draft");
        check(snapshot.resolve("other:house").minGapBlocks() == 120, "global inheritance");
        check(snapshot.resolve("test:house").minGapBlocks() == 180, "mod inheritance");
        check(snapshot.resolve("test:village").minGapBlocks() == 240, "structure override");
        check(snapshot.resolve("test:village").maxCutBlocks() == 1, "partial override inheritance");
        Override beachVillage = new Override();
        beachVillage.surfaceMode = StructurePlacementConfig.SurfaceMode.SURFACE;
        d.structures.put("towns_and_towers:village_beach", beachVillage);
        var beachPolicy = StructurePlacementConfig.validate(d).resolve("towns_and_towers:village_beach");
        check(beachPolicy.surfaceMode() == StructurePlacementConfig.SurfaceMode.SURFACE
                        && beachPolicy.maxCutBlocks() == 3 && beachPolicy.maxFillBlocks() == 4
                        && beachPolicy.blendRadiusBlocks() == 12,
                "beach village surface override keeps the bounded foundation defaults");
        d.structures.remove("towns_and_towers:village_beach");
        mod.minGapBlocks = 500;
        check(snapshot.resolve("test:house").minGapBlocks() == 180, "snapshot detached from UI draft");
        snapshot.document().global.minGapBlocks = 700;
        check(snapshot.global().minGapBlocks() == 120, "document copy detached");
        d.global.minGapBlocks = 99; invalid(d); d.global.minGapBlocks = 120;
        d.global.spacingMultiplier = Double.NaN; invalid(d); d.global.spacingMultiplier = 1.4;
        d.structures.put("bad", structure); invalid(d); d.structures.remove("bad");
        d.structures.put("minecraft:ruined_portal", null); invalid(d); d.structures.remove("minecraft:ruined_portal");
        d.global.maxCandidateOffsetBlocks = 8; invalid(d); d.global.maxCandidateOffsetBlocks = 7;
        d.global.maxCandidateAttempts = 10; invalid(d); d.global.maxCandidateAttempts = 9;
        StructurePlacementConfig.save(d);
        check(StructurePlacementConfig.readDocument().global.spacingMultiplier == 1.4, "disk roundtrip");
        check(StructurePlacementConfig.readDocument().structures.get("minecraft:ruined_portal").spacingMultiplier == 2.0,
                "older config is upgraded with the ruined-portal distance default");
        Object registry = new Object(); Path world = root.resolve("world");
        StructurePlacementConfig.bindWorld(registry, world);
        String originalPin = Files.readString(world.resolve("data/td-structure-placement.json"));
        Path distances=root.resolve("config/terrain-diffusion-structure-distances.json");
        String defaults=Files.readString(distances);
        var initialRules=StructurePlacementConfig.snapshotFor(registry);
        check(initialRules.resolve(mine).reservationRadiusBlocks() == 135, "new world pins large start radius");
        Path legacyWorld = root.resolve("old-radius-world");
        Path legacyPin = legacyWorld.resolve("data/td-structure-placement.json");
        Files.createDirectories(legacyPin.getParent());
        Files.writeString(legacyPin, "{\"global\":{\"reservationRadiusBlocks\":112}}");
        Object legacyRegistry = new Object();
        StructurePlacementConfig.bindWorld(legacyRegistry, legacyWorld);
        var oldMine = StructurePlacementConfig.snapshotFor(legacyRegistry).resolve(mine);
        check(oldMine.reservationRadiusBlocks() == 112 && oldMine.minGapBlocks() == 120,
                "current synthetic ID refreshes distances without overriding pinned global radius");
        StructurePlacementConfig.unbindWorld(legacyRegistry);
        String desert="minecraft:village_desert", otherDesert="mmv:desert_village";
        check(defaults.contains("sameIdGapBlocks") && defaults.contains("desertVillageGapBlocks")
                && initialRules.gap(desert).against(initialRules.gap(otherDesert))==1000,"generated distance defaults");
        check(!originalPin.contains("sameIdGapBlocks"),"pair distances are not terrain settings");
        String custom="""
                {"version":1,"desertVillageGapBlocks":650,"sameIdGapBlocks":{
                    "minecraft:village_desert":1500,"test:house":4096,"other:house":1}}
                """;
        Files.writeString(distances,custom);
        var parallel=new Object(); StructurePlacementConfig.bindWorld(parallel,root.resolve("parallel"));
        var parallelRules=StructurePlacementConfig.snapshotFor(parallel);
        check(parallelRules.gap(desert).against(parallelRules.gap(otherDesert))==650,"custom desert group");
        check(parallelRules.gap(desert).against(parallelRules.gap(desert))==1500,"stronger same-ID rule");
        check(parallelRules.gap("test:house").against(parallelRules.gap("test:house"))==4096,"non-village same-ID rule");
        check(parallelRules.gap("other:house").against(parallelRules.gap("other:house"))==120,"base floor preserved");
        check(parallelRules.gap("test:house").against(parallelRules.gap("other:house"))==500,"different IDs retain policy gap");
        check(initialRules.gap(desert).against(initialRules.gap(desert))==1000,"live worlds have independent rules");
        try { parallelRules.distances().sameIdGapBlocks().clear(); throw new AssertionError("mutable pair rules"); }
        catch (UnsupportedOperationException expected) { }
        check(StructurePlacementConfig.snapshotFor(registry).global().minGapBlocks() == 120, "initial binding");
        d.global.minGapBlocks = 300; StructurePlacementConfig.save(d);
        check(StructurePlacementConfig.snapshotFor(registry).global().minGapBlocks() == 120, "live world pinned");
        StructurePlacementConfig.unbindWorld(registry);
        Object restartedRegistry = new Object();
        StructurePlacementConfig.bindWorld(restartedRegistry, world);
        check(StructurePlacementConfig.snapshotFor(restartedRegistry).distances().equals(parallelRules.distances()),
                "old world picks up new distance file on restart");
        check(custom.equals(Files.readString(distances)),"main settings save leaves pair file unchanged");
        for (String invalid : new String[]{"{broken", "[]", "{\"version\":2}", "{\"typo\":100}",
                "{\"desertVillageGapBlocks\":-1}", "{\"sameIdGapBlocks\":null}", "{\"sameIdGapBlocks\":{\"bad\":123}}",
                "{\"sameIdGapBlocks\":{\"a:b\":4097}}", "{\"sameIdGapBlocks\":{\"a:b\":1.5}}",
                "{\"sameIdGapBlocks\":{\"a:b\":\"500\"}}", "{\"sameIdGapBlocks\":{\"a:b\":null}}"}) {
            Files.writeString(distances,invalid);
            try { StructurePlacementConfig.snapshot(); throw new AssertionError("Bad distances accepted: "+invalid); }
            catch (IllegalStateException expected) { }
            check(invalid.equals(Files.readString(distances)),"invalid distances must not be overwritten");
        }
        Files.delete(distances);
        check(StructurePlacementConfig.snapshot().distances().equals(initialRules.distances())
                && defaults.equals(Files.readString(distances)),"deleted distance file regenerated");
        check(StructurePlacementConfig.snapshotFor(restartedRegistry).global().minGapBlocks() == 300, "restart refreshes distance");
        var terrainBefore = StructurePlacementConfig.snapshotFor(restartedRegistry).resolve("new_mod:house");
        d.global.maxCutBlocks = 7;
        d.global.spacingMultiplier = 2.0;
        d.villageDistribution.targetMeanNearestNeighborBlocks=640;
        d.villageDistribution.basicSharePercent=80;
        var newNamespace = new StructurePlacementConfig.Override(); newNamespace.minGapBlocks = 400; newNamespace.maxFillBlocks = 8;
        d.namespaces.put("new_mod",newNamespace);
        var newId = new StructurePlacementConfig.Override();newId.minGapBlocks = 500;newId.maxCutBlocks = 8;
        d.structures.put("new_mod:house",newId);
        StructurePlacementConfig.save(d);
        Object updatedRegistry = new Object(); StructurePlacementConfig.bindWorld(updatedRegistry, world);
        var updated = StructurePlacementConfig.snapshotFor(updatedRegistry);
        check(updated.resolve(mine).reservationRadiusBlocks() == 135 && updated.resolve(mine).minGapBlocks() == 300,
                "large start radius survives distance refresh");
        check(updated.resolve("new_mod:other").minGapBlocks() == 400 && updated.resolve("new_mod:house").minGapBlocks() == 500, "new scope distance overrides");
        check(updated.global().spacingMultiplier() == 2.0, "density updates on reload");
        check(updated.villages().enabled() && updated.villages().targetMeanNearestNeighborBlocks()==640
                && updated.villages().basicSharePercent()==80, "village distribution refreshes on reload without changing terrain pin");
        check(updated.resolve("new_mod:house").maxCutBlocks() == terrainBefore.maxCutBlocks()
                && updated.resolve("new_mod:other").maxFillBlocks() == terrainBefore.maxFillBlocks(), "geometry remains pinned for new scopes");
        check(StructurePlacementConfig.validate(updated.document()).resolve("new_mod:house").equals(updated.resolve("new_mod:house")), "effective snapshot document is consistent");
        d.namespaces.remove("new_mod"); d.structures.remove("new_mod:house");
        d.namespaces.clear(); d.structures.clear(); StructurePlacementConfig.save(d);
        Object removedRegistry = new Object();StructurePlacementConfig.bindWorld(removedRegistry,world);
        check(StructurePlacementConfig.snapshotFor(removedRegistry).resolve("new_mod:house").minGapBlocks() == 300, "removed current scope inherits global distance");
        check(StructurePlacementConfig.snapshotFor(removedRegistry).resolve("test:village").minGapBlocks() == 300
                && StructurePlacementConfig.snapshotFor(removedRegistry).resolve("test:village").maxCutBlocks() == 1,
                "removed pinned scope retains terrain but inherits current global distance");
        check(originalPin.equals(Files.readString(world.resolve("data/td-structure-placement.json"))), "distance refresh never rewrites geometry pin");
        String frozen = Files.readString(world.resolve("data/td-structure-placement.json"));
        check(frozen.contains("maxFillBlocks") && frozen.contains("surfaceMode"), "world snapshot stores resolved defaults");
        Object nextRegistry = new Object(); StructurePlacementConfig.bindWorld(nextRegistry, root.resolve("next-world"));
        check(StructurePlacementConfig.snapshotFor(nextRegistry).global().minGapBlocks() == 300, "new world uses new defaults");
        for (boolean pinned : new boolean[]{false,true}) for (boolean current : new boolean[]{false,true}) {
            Document matrix = new Document(); matrix.enabled = pinned; matrix.villageDistribution.enabled = true;
            StructurePlacementConfig.save(matrix);
            Path matrixWorld = root.resolve("matrix-"+pinned+"-"+current);
            Object initial = new Object(); StructurePlacementConfig.bindWorld(initial,matrixWorld);
            StructurePlacementConfig.unbindWorld(initial);
            matrix.enabled = current; StructurePlacementConfig.save(matrix);
            Object rebound = new Object(); StructurePlacementConfig.bindWorld(rebound,matrixWorld);
            var matched = StructurePlacementConfig.snapshotMatching(candidate -> candidate == rebound);
            check(matched != null && matched.enabled() == pinned, "placement rewrite uses pinned enablement");
            check(matched.villages().enabled(), "village setting survives pinned enabled matrix");
            StructurePlacementConfig.unbindWorld(rebound);
            try {
                StructurePlacementConfig.snapshotMatching(candidate -> candidate == rebound);
                throw new AssertionError("unbound registry enabled synthetic placement");
            } catch (IllegalStateException expected) { }
        }
        Files.writeString(world.resolve("data/td-structure-placement.json"), "{broken");
        try { StructurePlacementConfig.bindWorld(new Object(), world); throw new AssertionError("corrupt world policy ignored"); }
        catch (IllegalStateException expected) { }
        for (String invalidJson : new String[]{"{\"global\":{\"surfaceMode\":\"unknown\"}}", "{\"global\":{\"minGapBlocks\":100.5}}", "{\"global\":{\"minDistance\":100}}",
                "{\"villageDistribution\":{\"enabled\":\"true\"}}", "{\"villageDistribution\":{\"basicSharePercent\":70.5}}",
                "{\"villageDistribution\":{\"targetMeanNearestNeighborBlocks\":null}}", "{\"villageDistribution\":{\"spacing\":500}}"}) {
            Files.writeString(StructurePlacementConfig.configPath(), invalidJson);
            try { StructurePlacementConfig.readDocument(); throw new AssertionError("Bad config silently accepted: " + invalidJson); }
            catch (java.io.IOException expected) { }
        }
        System.out.println("PASS: config inheritance, validation, immutability, atomic persistence and world pinning");
    }
}
