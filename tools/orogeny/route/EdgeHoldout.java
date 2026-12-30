import com.google.gson.GsonBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Independent, fixed holdout for ValleyBanks and ContourBanks. No configuration search. */
public final class EdgeHoldout {
    private static final int W=RouteExperiment.W,H=RouteExperiment.H,MID=RouteExperiment.MID;
    private static final int[] OFFSET_X={-4,3,5,-2,4,-5};
    private static final int[] OFFSET_Z={3,-4,2,5,-3,-2};
    private static final int[] WIDTH={3,5,7,5,7,3};

    static String signature(int[] raw) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        for(int value:raw) {
            digest.update((byte)(value>>>8));
            digest.update((byte)value);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static RouteExperiment.Terrain build(RouteExperiment.Site site,int version) {
        // The old generator couples width to phase. Take the complete new phase's
        // terrain first, then write that relief into a plan with independent width.
        var generated=new RouteExperiment.Terrain(site,version);
        int v=version-3;
        var terrain=new RouteExperiment.Terrain(site,switch(WIDTH[v]){case 3->1;case 5->0;default->2;});
        for(int x=0;x<W;x++){
            int sampleX=Math.clamp(x-OFFSET_X[v],0,W-1);
            int low=Integer.MAX_VALUE;
            for(int z=0;z<H;z++) {
                int sampleZ=z-OFFSET_Z[v];
                if(version%2==0)sampleZ=2*MID-sampleZ;
                int y=generated.ground[Math.clamp(sampleZ,0,H-1)][sampleX];
                terrain.raw[z*W+x]=terrain.ground[z][x]=(short)y;
                if(Math.abs(z-MID)<=terrain.radius+1)low=Math.min(low,y);
            }
            terrain.initial[x]=low;
        }
        if(terrain.initial[0]!=88||terrain.initial[W-1]!=82)throw new AssertionError("Endpoint drift");
        return terrain;
    }

    public static void main(String[] args)throws Exception {
        Set<String> seen=new HashSet<>();
        for(var site:RouteExperiment.SITES)for(int version=0;version<3;version++)
            seen.add(signature(new RouteExperiment.Terrain(site,version).raw));
        var rows=new ArrayList<Map<String,Object>>();
        for(var site:RouteExperiment.SITES) {
            if(site.id().equals("flat"))continue;
            for(int version=3;version<=8;version++) {
                int v=version-3;
                var terrain=build(site,version);
                String id=signature(terrain.raw);
                if(!seen.add(id))throw new AssertionError("Repeated terrain "+site.id()+" "+version);
                var output=EdgeExperiment.scene(terrain,"FK");
                Object metrics=output.get("metrics");
                if(metrics==null) {
                    var variants=(Map<?,?>)output.get("variants");
                    metrics=Map.of("F",((Map<?,?>)variants.get("F")).get("metrics"),
                                   "K",((Map<?,?>)variants.get("K")).get("metrics"));
                }
                rows.add(Map.of("id",site.id(),"phase",version,"offsetX",OFFSET_X[v],"offsetZ",OFFSET_Z[v],
                        "reflected",version%2==0,"channelWidth",WIDTH[v],"groundSha256",id,"metrics",metrics));
            }
        }
        Files.writeString(Path.of(args[0]),new GsonBuilder().create().toJson(rows),StandardCharsets.UTF_8);
    }
}
