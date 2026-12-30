"""Offline queue-order regression checks with in-memory stand-ins for both clients."""
from pathlib import Path
import tempfile
import os
import subprocess
import re

HERE=Path(__file__).resolve().parent
JDK=Path(os.environ['APPDATA'])/'PrismLauncher/java/java-runtime-delta/bin'
PACKAGE=Path('dev/juyoung/bettercubiclod')
BRIDGE=HERE.parents[1]/'src/main/java'/PACKAGE
COMPAT=BRIDGE
TEST="""
package dev.juyoung.bettercubiclod;
import java.util.Optional;
class CubePos {
    static int x(long k){return 5;}
    static int y(long k){return (int)k;}
    static int z(long k){return 4;}
}
class ClientCubeHandler {
    static boolean pending;
    static boolean isLightPending(ClientLevel l,int x,int y,int z){return pending;}
}
class ClientLevel {
    LevelChunk chunk=new LevelChunk();
    ClientLevel getChunkSource(){return this;}
    LevelChunk getChunkNow(int x,int z){return chunk;}
    ClientLevel getLightEngine(){return this;}
    ClientLevel getLayerListener(LightLayer l){return this;}
    DataLayer held;
    DataLayer getDataLayerData(SectionPos p){return held;}
    ClientLevel dimension(){return this;}
    Object location(){return this;}
}
class WorldIdentifier {
    static Object of(ClientLevel l){return l;}
}
enum CubeStatus { EMPTY, FULL }
interface ICubicColumn {
    boolean bcc$isCubic();
    ColumnState bcc$state();
    boolean bcc$isSentinel(int i);
}
class ColumnState {
    boolean received=true;
    boolean isValidIndex(int i){return i==0;}
    boolean wasGenerated(int i){return received;}
    CubeStatus status(int i){return received?CubeStatus.FULL:CubeStatus.EMPTY;}
}
class LevelChunk implements ICubicColumn {
    ColumnState state=new ColumnState();
    public boolean bcc$isCubic(){return true;}
    public ColumnState bcc$state(){return state;}
    public boolean bcc$isSentinel(int i){return EmptyCubeSection.isSentinel(sections[i]);}
    LevelChunkSection[] sections={new LevelChunkSection(new States(),5)};
    LevelChunkSection[] getSections(){return sections;}
    int getSectionIndexFromSectionY(int y){return 0;}
}
class States {
    int value=1;
    States copy(){var n=new States();n.value=value;return n;}
}
record LevelChunkSection(States getStates,int getBiomes) {
    boolean hasOnlyAir(){return getStates.value==0;}
}
class EmptyCubeSection {
    static boolean isSentinel(LevelChunkSection s){return s.getStates().value==-1;}
}
class VoxyConfig {
    static VoxyConfig CONFIG=new VoxyConfig();
    boolean enabled=true, ingestEnabled=true;
}
class CubicConfig {static boolean voxyBridgeEnabled(){return true;}}
class LogUtils { static LogUtils getLogger(){return new LogUtils();} void info(Object... ignored){} }
record CubeDataPayload(long cubeKey,Optional<byte[]> blockLight,Optional<byte[]> skyLight){}
record DataLayer(byte[] bytes){
    DataLayer(){this(new byte[2048]);}
    DataLayer copy(){return new DataLayer(bytes.clone());}
}
enum LightLayer {SKY,BLOCK}
class SectionPos {static SectionPos of(int x,int y,int z){return new SectionPos();}}
class VoxelIngestService {
    static int sent;
    static LevelChunkSection last;
    static DataLayer sky;
    static boolean rawIngest(Object id,LevelChunkSection s,int x,int y,int z,DataLayer block,DataLayer sl) {
        assert !ClientCubeHandler.pending && x==5 && y==7 && z==4;
        sent++;last=s;sky=sl;return true;
    }
}
public class QueueTest {
    static int applied;
    public static void main(String[] args) {
        var l=new ClientLevel();
        var s=l.chunk.sections[0];
        var sky=new byte[2048];sky[0]=27;
        var first=new CubeDataPayload(7,Optional.empty(),Optional.of(new byte[0]));
        var next=new CubeDataPayload(7,Optional.empty(),Optional.of(sky));
        var a=VoxyBridge.afterLighting(l,s,first,()->{applied++;ClientCubeHandler.pending=false;});
        var b=VoxyBridge.afterLighting(l,s,next,()->{applied++;ClientCubeHandler.pending=false;});
        ClientCubeHandler.pending=true;
        a.run();
        assert applied==1 && VoxelIngestService.sent==0;
        b.run();
        assert applied==2 && VoxelIngestService.sent==1;
        s.getStates().value=3;sky[0]=11;
        assert VoxelIngestService.last.getStates().value==1 && VoxelIngestService.sky.bytes()[0]==27;
        ClientCubeHandler.pending=true;
        var c=VoxyBridge.afterLighting(l,s,next,()->{applied++;ClientCubeHandler.pending=false;});
        VoxyBridge.leaving(l,l.chunk,7);
        c.run();
        assert applied==3 && VoxelIngestService.sent==1;
        var old=VoxyBridge.afterLighting(l,s,next,()->applied++);
        l.chunk=new LevelChunk();
        old.run();
        assert applied==4 && VoxelIngestService.sent==1;
        s=l.chunk.sections[0];
        s.getStates().value=-1;
        VoxyBridge.afterLighting(l,s,next,()->applied++).run();
        VoxyBridge.leaving(l,l.chunk,7);
        assert applied==5 && VoxelIngestService.sent==1;
        s.getStates().value=0;
        VoxyBridge.afterLighting(l,s,first,()->applied++).run();
        assert applied==6 && VoxelIngestService.sent==2 && VoxelIngestService.last.hasOnlyAir();
        ClientCubeHandler.pending=true;
        VoxyBridge.afterLighting(l,s,next,()->applied++).run();
        assert applied==7 && VoxelIngestService.sent==2;
        ClientCubeHandler.pending=false;
        VoxyBridge.leaving(l,l.chunk,7);
        assert VoxelIngestService.sent==3;
        l.chunk.state.received=false;
        VoxyBridge.afterLighting(l,s,next,()->{}).run();
        VoxyBridge.leaving(l,l.chunk,7);
        assert VoxelIngestService.sent==3;
        l.chunk.state.received=true;
        l.held=new DataLayer();
        l.held.bytes()[0]=66;
        s.getStates().value=7;
        VoxyBridge.afterLighting(l,s,new CubeDataPayload(7,Optional.empty(),Optional.empty()),()->{}).run();
        l.held.bytes()[0]=12;
        assert VoxelIngestService.sent==4 && VoxelIngestService.sky.bytes()[0]==66;
        VoxyBridge.afterLighting(l,s,first,()->{}).run();
        assert VoxelIngestService.sent==5 && VoxelIngestService.sky.bytes()[0]==0;
        VoxyConfig.CONFIG.enabled=false;
        VoxyBridge.afterLighting(l,s,next,()->applied++).run();
        assert applied==8 && VoxelIngestService.sent==5;
        System.out.println("Passed queue replacement, ordering, immutable snapshot, unload, replacement chunk, placeholder, real air, pending light, empty shells, late incoming blocks, omitted/empty lights and disabled Voxy");
    }
}
"""

with tempfile.TemporaryDirectory(dir=HERE) as tmp:
    root=Path(tmp)
    source=(BRIDGE/'VoxyBridge.java').read_text(encoding='utf8')
    source=re.sub(r'^import (?!java\.).*;$','',source,flags=re.M)
    (root/'VoxyBridge.java').write_text(source,encoding='utf8')
    (root/'QueueTest.java').write_text(TEST,encoding='utf8')
    subprocess.run([JDK/'javac.exe','--release','21','-encoding','UTF-8','-d',root,
                    COMPAT/'VoxyHeight.java',root/'VoxyBridge.java',root/'QueueTest.java'],check=True)
    subprocess.run([JDK/'java.exe','-ea','-cp',root,'dev.juyoung.bettercubiclod.QueueTest'],check=True)
