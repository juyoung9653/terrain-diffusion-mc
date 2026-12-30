"""Offline D/E/F route comparisons. Compiles only Java helpers, never a game or Gradle."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from run_bank_sim import ROOT, SOURCES, require, sha

# Expose package-local methods without changing the water solver or game code.
BRIDGE="""
package com.github.xandergos.terraindiffusionmc.hydrology;
public final class ValleyFlowBridge {
    private final BankFlowSimulation.Water water;
    private final int[] sources;
    public ValleyFlowBridge(int width,int height,int[] floor,int[] source) {
        sources=source;
        var site=new BankFlowSimulation.Site("route","",width,height,0,0);
        water=new BankFlowSimulation.Water(site,floor,sources);
    }
    public static int pressure(OrogenyWaterTile t,int z,int x) {
        return OrogenySpillPolicy.nearbyWaterTop(t,z,x,Integer.MAX_VALUE,false);
    }
    public int get(int i,int y){return water.get(i,y);}
    public int wet(){return water.wetBanks(sources);}
    public void advance(){water.run();}
    public int disconnected(){return water.disconnected(sources);}
}
"""


def compile_run(args, work):
    homes=[args.java_home, os.getenv("JAVA_HOME"), Path(os.getenv("APPDATA","."))/"PrismLauncher/java/java-runtime-delta"]
    def binary(name):
        exe=name+(".exe" if os.name=="nt" else "")
        return next((Path(h)/"bin"/exe for h in homes if h and (Path(h)/"bin"/exe).is_file()),shutil.which(name) or name)
    def jar(supplied,pattern):
        caches=[ROOT/".gradle",ROOT.parent.parent/".gradle",Path(os.getenv("GRADLE_USER_HOME",Path.home()/".gradle"))]
        path=supplied or next((p for c in caches for p in c.glob("caches/modules-2/files-2.1/"+pattern)),None)
        require(path and path.is_file(),"Missing local jar "+pattern)
        return str(path)
    jars=os.pathsep.join((jar(args.gson,"com.google.code.gson/gson/*/*/gson-2.10.1.jar"),
                          jar(args.slf4j,"org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar")))
    src=[*SOURCES,*(HERE/name for name in ("ValleyRoute.java","ValleyBanks.java","RouteExperiment.java"))]
    hashes={f.relative_to(ROOT).as_posix():sha(f) for f in [*src,Path(__file__).resolve(),HERE.parent/"run_bank_sim.py"]}
    bridge=work/"ValleyFlowBridge.java"
    bridge.write_text(BRIDGE,encoding="utf8")
    result=work/"result.json"
    subprocess.run([binary("javac"),"-proc:none","--release","21","-encoding","UTF-8","-cp",jars,
                    "-d",work,*src,bridge],check=True)
    subprocess.run([binary("java"),"-cp",str(work)+os.pathsep+jars,"RouteExperiment",result],check=True)
    require(all(sha(ROOT/n)==h for n,h in hashes.items()),"Source changed during execution")
    return json.loads(result.read_bytes()),hashes


def verify_geometry(scene):
    w,d=scene["width"],scene["depth"]
    g=scene["ground"]
    require(len(g)==w*d and set(scene["variants"])==set("DEF"),"Scene shape")
    for k,v in scene["variants"].items():
        m=v["metrics"]
        keys=("bed","source","wall","wallBase","flow","flowLevel")
        require(all(len(v[f])==w*d for f in keys),"Column count")
        check=dict(addedWalls=0,bankCuts=0,bankFill=0,channelFill=0,fullBedCut=0,sourceBlocks=0,wetBanks=0,
                   aboveGround=0,aboveGroundMax=0,aboveGroundBlocks=0,
                   groundGap2=0,settledGap2=0,outsideWaterBlocks=0,riverColumns=0)
        for i,(bed,source,wall,lo,flow,level) in enumerate(zip(*(v[f] for f in keys))):
            if wall is not None:
                require(source is None and bed<lo<=wall,"Wall span")
                check["addedWalls"]+=wall-lo+1
            if flow is not None:
                require(flow>max(y for y in (bed,source,wall) if y is not None) and 1<=level<=8,"Water extent")
            if source is None:
                check["bankCuts"]+=max(0,g[i]-bed)
                check["bankFill"]+=max(0,bed-g[i])
                if flow is not None:
                    check["wetBanks"]+=1
                    check["outsideWaterBlocks"]+=flow-(wall if wall is not None else bed)
            else:
                check["riverColumns"]+=1
                check["aboveGround"]+=source>g[i]
                check["aboveGroundMax"]=max(check["aboveGroundMax"],source-g[i])
                check["aboveGroundBlocks"]+=max(0,source-g[i])
                check["groundGap2"]+=abs(source-g[i])>=2
                check["settledGap2"]+=abs((flow if flow is not None else source)-g[i])>=2
                check["fullBedCut"]+=max(0,g[i]-bed)
                check["channelFill"]+=max(0,bed-g[i])
                check["sourceBlocks"]+=source-bed
        check["totalEarthwork"]=sum(check[f] for f in ("addedWalls","bankCuts","bankFill","channelFill","fullBedCut"))
        check["dryFillTotal"]=check["addedWalls"]+check["bankFill"]
        path=[x+w*z for x,z in enumerate(v["center"])]
        for metric,settled in (("uphillSteps",False),("settledUphillSteps",True)):
            line=[v["flow"][i] if settled and v["flow"][i] is not None else v["source"][i] for i in path]
            check[metric]=sum(y>x for x,y in zip(line,line[1:]))
        bad={f:(total,m[f]) for f,total in check.items() if total!=m[f]}
        require(not bad,f"{scene['id']} {k} mismatch {bad}")


def totals(rows):
    out={}
    for mode in "DEF":
        a=[r["metrics"][mode] for r in rows]
        values={k:sum(m[k] for m in a) for k in (
            "riverColumns","aboveGround","aboveGroundBlocks","movedSections","uphillSteps","settledUphillSteps",
            "fullBedCut","channelFill","bankCuts","bankFill","addedWalls","dryFillTotal","totalEarthwork",
            "bankGap2","settledBankGap2","higherDrySteps","raisedBankCells","dryCliffCells","wetBanks","wetBanksAt80",
            "disconnected","disconnectedAt80")}
        for k in ("maxDepth","aboveGroundMax","maxDetour","longestWall","longestRaisedBank","longestDryCliff",
                  "longestBankStep","longestSettledBankStep"):
            values[k]=max(m[k] for m in a)
        values["minDepth"]=min(m["minDepth"] for m in a)
        out[mode]=values
    return out


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,default=ROOT/"build/valley-sim")
    for opt in ("java-home","gson","slf4j"):
        parser.add_argument("--"+opt,type=Path)
    args=parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output,prefix="route-") as tmp:
        data,hashes=compile_run(args,Path(tmp))
    variations=data.pop("variations")
    require(len(variations)==12 and len(data["scenes"])==6,"Missing fixtures")
    rows=[]
    for s in data["scenes"]:
        verify_geometry(s)
        rows.append(dict(id=s["id"],version=0,channelWidth=5,metrics={k:v["metrics"] for k,v in s["variants"].items()}))
    scenes=args.output/"scenes.json"
    scenes.write_bytes((json.dumps(data,ensure_ascii=False,separators=(",",":"))+"\n").encode("utf8"))
    counts=("wetBanks","wetBanksAt40","wetBanksAt60","wetBanksAt80","disconnected","disconnectedAt80")
    problems=[]
    control_spills=[]
    for row in rows+variations:
        for mode,m in row["metrics"].items():
            if mode=="D" and any(m[f] for f in counts):
                control_spills.append((row["id"],row["version"],mode))
            if mode!="D" and (any(m[f] for f in counts) or m["uphillSteps"]):
                problems.append((row["id"],row["version"],mode))
            if row["id"]=="flat":
                require(m["movedSections"]==m["addedWalls"]==m["bankCuts"]==m["bankFill"]==0,"Flat control")
    report={"schema":1,"sources":hashes,"scenesSha256":sha(scenes),"problems":problems,
            "baselineDLeaksOrDisconnects":control_spills,
            "totals":{"main":totals(rows),"all":totals(rows+variations)},
            "rerun":"python -B -X utf8 tools/orogeny/route/run_routes.py",
            "model":["Synthetic eastbound input with fixed endpoints and depth 3. No world or game is loaded.",
                     "D runs fitPlains on the reference trace. E routes it, F also blends the dry banks.",
                     "D uses production seals. E limits pressure from connected sources within six steps to one block.",
                     "F blends dry terrain without a separate seal. D observations are reported separately from E/F failures.",
                     "Added walls count a separate seal. Dry fill includes both bank soil and walls. Raised banks use final height.",
                     "A bank run counts successive cross-sections on the same side. A dry cliff is a step of at least two to the next land column.",
                     "20 synchronous updates before display. 40/60/80 test delayed flow. No game timing or caves.",
                     "Upward steps count adjacent centerline columns, comparing integer top blocks. No sub-block levels."],
            "scenes":rows,"variations":variations}
    (args.output/"results.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n",encoding="utf8")
    print("main D/E/F: uphill, settled uphill, detour, cut+fill, walls, long wall, long bank, leak")
    for r in rows:
        print(r["id"],*(str([m[f] for f in ("uphillSteps","settledUphillSteps","maxDetour","totalEarthwork",
              "addedWalls","longestWall","longestBankStep","wetBanksAt80")]) for m in r["metrics"].values()))
    print("D baseline observations",control_spills,"E/F issues",problems)
    require(not problems,"Route regression")


if __name__=="__main__":
    main()
