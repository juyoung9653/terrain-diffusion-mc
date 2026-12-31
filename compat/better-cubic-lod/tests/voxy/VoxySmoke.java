package dev.juyoung.bclprobe;

import dev.fallingcloud.bettercubicchunks.server.ICubicServerLevel;
import dev.fallingcloud.bettercubicchunks.chunk.EmptyCubeSection;
import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.nio.file.Files;
import java.nio.file.Path;

/** Reads Voxy's existing engine. Never constructs a world engine or requests an absent MC chunk. */
@Mod("bclprobe")
public class VoxySmoke {
    private int stage, ticks;
    private volatile boolean cubic;
    private volatile long seed;
    private JsonObject saved;
    private int moved, remote;
    private static final class Cubes {
        static boolean active(net.minecraft.server.level.ServerLevel level) {
            return ((ICubicServerLevel) level).bcc$cubic() != null;
        }
        static boolean missing(Minecraft mc, net.minecraft.world.level.chunk.LevelChunkSection section,int x,int y,int z) {
            return EmptyCubeSection.isSentinel(section) || ClientCubeHandler.isLightPending(mc.level,x,y,z);
        }
    }
    private BlockPos firstPos;
    private String lastScreen = "";
    public VoxySmoke() { NeoForge.EVENT_BUS.addListener(this::tick); }

    private static long read(WorldEngine engine, BlockPos pos, int lod) {
        int x = pos.getX() >> lod, y = pos.getY() >> lod, z = pos.getZ() >> lod;
        var section = engine.acquireIfExists(lod, x >> 5, y >> 5, z >> 5);
        if (section == null) return 0;
        try {
            return section.copyData()[WorldSection.getIndex(x & 31, y & 31, z & 31)];
        } finally {
            section.release();
        }
    }

    private boolean sample(Minecraft mc, boolean terminal) {
        var id = WorldIdentifier.of(mc.level);
        if (id == null) return false;
        var engine = id.getNullable();
        if (engine == null || !engine.isLive()) return false;
        var pos = mc.player.blockPosition();
        var dim = mc.level.dimensionTypeRegistration().unwrapKey().orElseThrow().location().toString();
        if (!dim.endsWith(":terrain_diffusion_scale_2")) return false;
        int matches = 0, nonAir = 0, farNonAir = 0, biomeMatches = 0, lightMatches = 0;
        JsonArray rows = new JsonArray();
        for (int dx=-4; dx<=4; dx++) for (int dz=-4; dz<=4; dz++) {
            int cx=96+dx, cz=-96+dz;
            var chunk=mc.level.getChunkSource().getChunkNow(cx,cz);
            if (chunk == null) continue;
            var sections = chunk.getSections();
            // Fixed center column in each available chunk, highest loaded solid or fluid.
            search: for (int i=sections.length-1; i>=0; i--) {
                var section=sections[i];
                if (section.hasOnlyAir()) continue;
                int cy=chunk.getSectionYFromSectionIndex(i);
                if (cubic && Cubes.missing(mc,section,cx,cy,cz)) break;
                for (int y=15; y>=0; y--) {
                    var state=section.getBlockState(8,y,8);
                    if (state.isAir() || (!state.blocksMotion() && state.getFluidState().isEmpty())) continue;
                    var p=new BlockPos(cx*16+8,cy*16+y,cz*16+8);
                    long detailed=read(engine,p,0), far=read(engine,p,4);
                    var nearState=Mapper.isAir(detailed) ? null :
                            engine.getMapper().getBlockStateFromBlockId(Mapper.getBlockId(detailed));
                    if (nearState != null) nonAir++;
                    if (state.equals(nearState)) matches++;
                    if (!Mapper.isAir(far)) farNonAir++;
                    var biome = section.getBiomes().get(2,y>>2,2).unwrapKey().orElseThrow().location().toString();
                    var entries = engine.getMapper().getBiomeEntries();
                    int biomeId = Mapper.getBiomeId(detailed);
                    String nearBiome = nearState!=null && biomeId<entries.length ? entries[biomeId].biome : "";
                    int light = mc.level.getBrightness(LightLayer.SKY,p) | (mc.level.getBrightness(LightLayer.BLOCK,p)<<4);
                    if (biome.equals(nearBiome)) biomeMatches++;
                    if (nearState!=null && Mapper.getLightId(detailed)==light) lightMatches++;
                    JsonObject row=new JsonObject();
                    row.addProperty("x",p.getX()); row.addProperty("y",p.getY()); row.addProperty("z",p.getZ());
                    row.addProperty("client",state.toString()); row.addProperty("near",String.valueOf(nearState));
                    row.addProperty("biome",biome); row.addProperty("nearBiome",nearBiome);
                    row.addProperty("light",light); row.addProperty("nearLight",Mapper.getLightId(detailed));
                    row.addProperty("farStateId",Mapper.getBlockId(far));
                    rows.add(row);
                    break search;
                }
            }
        }
        System.out.println("BCLTEST grid=" + rows.size()+" near="+matches+" cubic="+cubic);
        if (!terminal && (rows.size()!=81 || !mc.player.onGround() || (cubic && nonAir<81))) return false;
        JsonObject report=new JsonObject();
        report.addProperty("firstPosition",firstPos.toShortString());
        report.addProperty("position",pos.toShortString());
        report.addProperty("alive",mc.player.isAlive());
        report.addProperty("inWall",mc.player.isInWall());
        report.addProperty("onGround",mc.player.onGround());
        var foot=mc.player.getOnPos();
        var footChunk=mc.level.getChunkSource().getChunkNow(foot.getX()>>4,foot.getZ()>>4);
        if (footChunk!=null) {
            var support=footChunk.getBlockState(foot);
            report.addProperty("feetY",mc.player.getY());
            report.addProperty("supportPosition",foot.toShortString());
            report.addProperty("supportState",support.toString());
            report.addProperty("supportCollision",!support.getCollisionShape(mc.level,foot).isEmpty());
        }
        report.addProperty("health",mc.player.getHealth());
        report.addProperty("ticks",ticks);
        report.addProperty("dimension",dim); report.addProperty("cubic",cubic); report.addProperty("seed",seed);
        report.addProperty("samples",rows.size()); report.addProperty("nearMatches",matches);
        report.addProperty("nearNonAir",nonAir); report.addProperty("farNonAir",farNonAir);
        report.addProperty("biomeMatches",biomeMatches); report.addProperty("lightMatches",lightMatches);
        report.add("rows",rows);
        System.out.println("BCLTEST samples=" + rows.size() + " matched=" + matches + " farNonAir=" + farNonAir);
        saved=report;
        save("voxy-surface.json");
        return true;
    }

    private void save(String path) {
        try { Files.writeString(Path.of(path),saved.toString(),java.nio.file.StandardOpenOption.CREATE_NEW); }
        catch(java.io.IOException ex){throw new RuntimeException(ex);}
    }

    private void move(Minecraft mc, int x, int y) {
        var server=mc.getSingleplayerServer();
        var uid=mc.player.getUUID();
        server.execute(()->{
            var player=server.getPlayerList().getPlayer(uid);
            player.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
            player.connection.teleport(x+0.5,y+0.5,-1535.5,90f,0f);
        });
    }

    private boolean far(Minecraft mc,boolean terminal) {
        var id=WorldIdentifier.of(mc.level);
        if(id==null) return false;
        var engine=id.getNullable();
        if(engine==null || !engine.isLive()) return false;
        int unloaded=0, solid=0, matches=0;
        for(var item:saved.getAsJsonArray("rows")) {
            var row=item.getAsJsonObject();
            int x=row.get("x").getAsInt(), y=row.get("y").getAsInt(), z=row.get("z").getAsInt();
            if(mc.level.getChunkSource().getChunkNow(x>>4,z>>4)==null) unloaded++;
            var p=new BlockPos(x,y,z);
            for(int d=0;d<=4;d++) {
                long cell=read(engine,p,d);
                String block=Mapper.isAir(cell)?"air":engine.getMapper().getBlockStateFromBlockId(Mapper.getBlockId(cell)).toString();
                row.addProperty("lod"+d,block);
                if(d==0 && row.get("client").getAsString().equals(block)) matches++;
                if(d==4) {
                    if(!Mapper.isAir(cell)) solid++;
                    row.addProperty("farStateId",Mapper.getBlockId(cell));
                    row.addProperty("below4",Mapper.getBlockId(read(engine,p.below(16),4)));
                    row.addProperty("below32",Mapper.getBlockId(read(engine,p.below(32),4)));
                }
            }
        }
        System.out.println("BCLTEST remote="+unloaded+" detailed="+matches+" far="+solid);
        if(!terminal && (unloaded!=81 || matches<80 || solid==0)) return false;
        saved.addProperty("unloaded",unloaded);saved.addProperty("farNonAir",solid);
        saved.addProperty("afterMatches",matches);saved.addProperty("remote",mc.player.blockPosition().toShortString());
        save("voxy-sample.json");
        return true;
    }

    private void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        String name = mc.screen == null ? "-" : mc.screen.getClass().getName();
        if (!name.equals(lastScreen)) { lastScreen = name; System.out.println("BCLTEST screen=" + name); }
        if (stage == 2 && (mc.screen instanceof DeathScreen || (mc.player!=null && mc.player.isDeadOrDying()))) {
            System.out.println("BCLTEST death at " + (mc.player==null ? "unknown" : mc.player.blockPosition()));
            stage = 3;
            if (mc.level!=null) mc.level.disconnect();
            mc.disconnect(new TitleScreen());
            return;
        }
        if (mc.getOverlay() != null) return;
        if (name.endsWith("LoadingErrorScreen")) {
            var issues = net.neoforged.fml.ModLoader.getLoadingIssues();
            if (issues.stream().anyMatch(issue -> issue.severity() == net.neoforged.fml.ModLoadingIssue.Severity.ERROR)) {
                System.out.println("BCLTEST error=" + issues);
                mc.stop(); return;
            }
            String label = net.neoforged.fml.i18n.FMLTranslations.parseMessage("fml.button.continue.launch");
            for (var child : mc.screen.children()) if (child instanceof Button b && b.active
                    && b.getMessage().getString().equals(label)) { b.onPress(); return; }
        }
        if (stage == 0 && mc.screen instanceof TitleScreen) {
            stage = 1;
            CreateWorldScreen.openFresh(mc, mc.screen);
        } else if (stage == 1 && mc.screen instanceof CreateWorldScreen create) {
            var state = create.getUiState();
            String key = state.getWorldType().preset().unwrapKey().orElseThrow().location().toString();
            System.out.println("BCLTEST default=" + key);
            if (key.equals("minecraft:normal") && !net.neoforged.fml.ModList.get().isLoaded("bettercubicchunks")) {
                state.setWorldType(state.getNormalPresetList().stream().filter(t -> t.preset()!=null
                        && t.preset().unwrapKey().orElseThrow().location().toString()
                        .equals("terrain-diffusion-mc:terrain_diffusion")).findFirst().orElseThrow());
            }
            String selected=state.getWorldType().preset().unwrapKey().orElseThrow().location().toString();
            System.out.println("BCLTEST selected="+selected);
            if (!selected.equals("terrain-diffusion-mc:terrain_diffusion")) { mc.stop(); stage=99; return; }
            state.setName("BclVoxyFresh");
            state.setSeed("6625205117135903454");
            stage = 2;
            create.keyPressed(257, 0, 0);
        } else if (stage == 2 && mc.screen instanceof ConfirmScreen confirm) {
            if (!confirm.getClass().equals(ConfirmScreen.class)) return;
            for (var child : confirm.children()) if (child instanceof Button b && b.active) {
                System.out.println("BCLTEST confirm=" + b.getMessage().getString()); b.onPress(); return;
            }
        } else if (stage == 2 && mc.level != null && mc.player != null && mc.screen == null) {
            if (++ticks == 1) {
                firstPos = mc.player.blockPosition();
                System.out.println("BCLTEST player=" + firstPos);
                var server = mc.getSingleplayerServer();
                server.execute(() -> {
                    var level = server.overworld();
                    seed=level.getSeed();
                    cubic=net.neoforged.fml.ModList.get().isLoaded("bettercubicchunks") && Cubes.active(level);
                    System.out.println("BCLTEST cubicWithSeed=" + cubic);
                });
            }
            if(saved==null && ticks>=240 && ticks%40==0 && seed!=0 && sample(mc,ticks>=1200)) {
                moved=ticks;move(mc,1536,16);return;
            }
            if(saved!=null && remote==0 && ticks-moved>=80 && ticks%20==0) {
                var chunk=mc.level.getChunkSource().getChunkNow(96,-96);
                boolean loaded=chunk!=null && mc.player.getY()<32;
                if(loaded && cubic) loaded=!Cubes.missing(mc,chunk.getSections()[chunk.getSectionIndex(16)],96,1,-96);
                var p=new BlockPos(1536,16,-1536);
                boolean solid=loaded && !chunk.getBlockState(p).isAir();
                if(solid || ticks-moved>=400) {
                    saved.addProperty("deepLoaded",loaded);
                    if(loaded) saved.addProperty("deepBlock",chunk.getBlockState(p).toString());
                    System.out.println("BCLTEST descent loaded="+loaded+" solid="+solid);
                    remote=ticks;move(mc,1856,330);return;
                }
            }
            if ((remote>0 && ticks-remote>=180 && ticks%60==0 && far(mc,ticks-remote>=540)) || ticks>=2250) {
                stage = 3;
                mc.level.disconnect();
                mc.disconnect(new TitleScreen());
            }
        } else if (stage == 3 && mc.screen instanceof TitleScreen) {
            stage = 4;
            System.out.println("BCLTEST disconnected");
            mc.stop();
        }
    }
}
