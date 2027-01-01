import com.github.xandergos.terraindiffusionmc.world.structure.StructureSiteCompatibility;
import com.github.xandergos.terraindiffusionmc.world.structure.TemplateGroundRules;
import static com.github.xandergos.terraindiffusionmc.world.structure.TemplateGroundRules.Action.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class StructureSiteCompatibilityTest {
    private static final String MONUMENT = "betteroceanmonuments:ocean_monument";
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static StructureSiteCompatibility.Bounds monumentBounds() {
        return new StructureSiteCompatibility.Bounds(100, 40, 200, 214, 103, 325); // 115 by 126 observed envelope
    }
    public static void main(String[] args) {
        String birch="towns_and_towers:village_birch_forest";
        for (int version=0;version<=7;version++)
            check(!StructureSiteCompatibility.extraGroundStep(version,birch,"FLUID_SPRINGS","BEARD_THIN"),"saved "+version);
        check(StructureSiteCompatibility.extraGroundStep(8,birch,"FLUID_SPRINGS","BEARD_THIN"),"birch village");
        check(StructureSiteCompatibility.extraGroundStep(8,"structory:firetower","RAW_GENERATION","BEARD_THIN"),"firetower");
        check(StructureSiteCompatibility.extraGroundStep(8,"other:house","RAW_GENERATION","BEARD_BOX"),"another mod");
        for (String step:new String[]{"UNDERGROUND_STRUCTURES","UNDERGROUND_DECORATION","STRONGHOLDS"})
            check(!StructureSiteCompatibility.extraGroundStep(8,birch,step,"BEARD_THIN"),"preserve "+step);
        for (String adjustment:new String[]{"NONE","BURY","ENCAPSULATE"})
            check(!StructureSiteCompatibility.extraGroundStep(8,birch,"RAW_GENERATION",adjustment),"preserve "+adjustment);
        for (String id:new String[]{"towns_and_towers:village_ocean","hopo:underwater/underwater_city",MONUMENT})
            check(!StructureSiteCompatibility.extraGroundStep(8,id,"FLUID_SPRINGS","BEARD_BOX"),"aquatic "+id);
        for (String path:new String[]{"village/desert/streets/straight_01","jungle/terminators/end","custom/sand_path_2"})
            check(TemplateGroundRules.road(path),"protect road: "+path);
        check(!TemplateGroundRules.road("village/plains/houses/broad_house"),"road partial token");
        for (String name:new String[]{"farmland","dirt_path","gravel","sandstone","stone","oak_planks","mud_bricks"})
            check(!TemplateGroundRules.SOILS.contains(name),"not a landscaping block: "+name);
        check(TemplateGroundRules.SOILS.containsAll(java.util.List.of("grass_block","dirt","sand")),"ordinary template soil");
        check(TemplateGroundRules.action(60,60,false,false,true,true)==KEEP,"retain original surface");
        check(TemplateGroundRules.action(59,60,false,false,true,true)==NATIVE,"underground stays native");
        check(TemplateGroundRules.action(61,60,true,false,true,true)==FILL,"one-block supported fill");
        check(TemplateGroundRules.action(61,60,true,false,true,false)==NATIVE,"no falling substrate over weak support");
        check(TemplateGroundRules.action(62,60,true,false,true,true)==NATIVE,"no material projection onto ledges");
        check(TemplateGroundRules.action(61,60,false,false,true,true)==NATIVE,"never project into fluid");
        check(TemplateGroundRules.action(60,60,false,true,false,false)==KEEP,"retain path and farmland");
        check(TemplateGroundRules.action(61,60,true,true,false,false)==KEEP,"do not bury path or farmland");
        var bounds = monumentBounds(); int columns = (int)bounds.columnCount();
        check(StructureSiteCompatibility.check("zens_better_ocean_monuments:monument",bounds,2,columns,63,
                (x,z) -> new StructureSiteCompatibility.Heights(42,62)).sampledColumns()==columns,"Zen full footprint");
        check(!StructureSiteCompatibility.check("zens_better_ocean_monuments:monument",bounds,2,columns,63,
                (x,z) -> new StructureSiteCompatibility.Heights(43,62)).accepted(),"Zen shallow edge");
        check(columns == 115 * 126, "fixture retains the observed full footprint");
        var deep = StructureSiteCompatibility.check(MONUMENT, bounds, 2, columns, 63,
                (x,z) -> new StructureSiteCompatibility.Heights(42,63));
        check(deep.accepted() && deep.applicable() && deep.sampledColumns()==columns,
                "uniform deep ocean accepts after every footprint column is checked");
        var corner = StructureSiteCompatibility.check(MONUMENT, bounds, 2, columns, 63,
                (x,z) -> x==bounds.maxX() && z==bounds.maxZ() ? new StructureSiteCompatibility.Heights(43,63) : new StructureSiteCompatibility.Heights(42,63));
        check(!corner.accepted() && corner.sampledColumns()==columns && corner.reason().contains("shallow floor"),
                "one shallow coast corner rejects the complete monument start");
        AtomicInteger skippedCalls=new AtomicInteger();
        var other=StructureSiteCompatibility.check("minecraft:monument",bounds,2,columns,63,(x,z)->{skippedCalls.incrementAndGet();return null;});
        check(other.accepted() && !other.applicable() && skippedCalls.get()==0,"vanilla monument remains outside YUNG-specific guard");
        for (var id:java.util.List.of("cataclysm:sunken_city","hopo:underwater/underwater_city",
                "towns_and_towers:village_ocean","towns_and_towers:pillager_outpost_ocean")) {
            check(StructureSiteCompatibility.check(id,bounds,3,columns,63,(x,z)->
                    new StructureSiteCompatibility.Heights(43,63)).accepted(),"deep site "+id);
            check(!StructureSiteCompatibility.check(id,bounds,3,columns,63,(x,z)->
                    new StructureSiteCompatibility.Heights(x==100 ? 44:42,63)).accepted(),"shoal "+id);
        }
        check(!StructureSiteCompatibility.check("farmers_structures:sushis",bounds,3,columns,63,(x,z)->
                new StructureSiteCompatibility.Heights(63,63)).accepted(),"dry bank");
        check(!StructureSiteCompatibility.check("terralith:spire",bounds,3,columns,63,(x,z)->
                new StructureSiteCompatibility.Heights(30,63)).accepted(),"floating ice base");
        AtomicInteger budgetCalls=new AtomicInteger();
        var budget=StructureSiteCompatibility.check(MONUMENT,bounds,2,columns-1,63,(x,z)->{budgetCalls.incrementAndGet();return new StructureSiteCompatibility.Heights(42,63);});
        check(!budget.accepted() && budget.sampledColumns()==0 && budgetCalls.get()==0 && budget.reason().contains("sample budget"),
                "insufficient sample budget fails closed before native height work");
        System.out.println("PASS: Better Ocean Monuments deep-water site compatibility and template ground rules");
    }
}
