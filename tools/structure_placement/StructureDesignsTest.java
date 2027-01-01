package com.github.xandergos.terraindiffusionmc.world.structure;

import com.google.gson.JsonParser;
import static com.github.xandergos.terraindiffusionmc.world.structure.StructureDesigns.*;

public final class StructureDesignsTest {
    public static void main(String[] args) {
        var source=JsonParser.parseString("""
            [{"family":"villages","members":{"minecraft:village_desert":"minecraft"}},
             {"family":"ruined_portals","members":{"minecraft:ruined_portal":"minecraft",
                 "minecraft:ruined_portal_desert":"minecraft"}},
             {"family":"nether_complexes","members":{"minecraft:bastion_remnant":"__bastion__"}}]
            """).getAsJsonArray();
        var result=byDesign(source).getAsJsonArray();
        assert result.size()==4;
        assert result.get(0).equals(source.get(0)) && result.get(3).equals(source.get(2));
        assert result.get(1).getAsJsonObject().getAsJsonObject("members").size()==2;
        var expanded=result.get(2).getAsJsonObject().getAsJsonObject("members");
        assert expanded.size()==12;
        assert expanded.get("minecraft:ruined_portal").equals(expanded.get("minecraft:ruined_portal_desert"));
        assert expanded.get("minecraft:ruined_portal").getAsString().equals("4/minecraft:portal");
        String portal="zens_better_ruined_portals:";
        assert expanded.get(portal+"ruined_portal").getAsString().equals("7/"+portal+"surface");
        assert expanded.get(portal+"ruined_portal_buried").getAsString().equals("4/"+portal+"buried");
        assert 3*startWeight(portal+"desert/small_1")==12;
        assert 2*startWeight(portal+"desert/medium_1")==6;
        assert startWeight(portal+"desert/grand")==3;
        assert weight("swamp_huts","betterwitchhuts:witch_hut")==7;
        assert startWeight("betterwitchhuts:witch_hut_sm")==4;
        assert startWeight("betterwitchhuts:witch_hut_lg")==2;
        assert startWeight("betterwitchhuts:witch_hut_double")==1;
        assert weight("jungle_temples","epic:epic_temple_ruin")==4;
        assert weight("jungle_temples","epic:epic_temple")==2;
        assert weight("jungle_temples","epic:epic_temple_large")==1;
        assert design("shipwrecks","minecraft:shipwreck").equals(design("shipwrecks","minecraft:shipwreck_beached"));
        System.out.println("PASS structure design weights, shared forms, villages and bastions");
    }
}
