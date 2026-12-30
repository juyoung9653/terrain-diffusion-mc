"""Compare the saved F plan with local source lowering. Pure Java, no game."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from run_routes import BRIDGE,ROOT,SOURCES,HERE,require,sha

PRIOR=ROOT/"build/valley-sim"
OUTPUT=ROOT/"build/edge-sim"


def run(args,modes,tmp):
    homes=[args.java_home,os.getenv("JAVA_HOME"),Path(os.getenv("APPDATA","."))/"PrismLauncher/java/java-runtime-delta"]
    def binary(name):
        exe=name+(".exe" if os.name=="nt" else "")
        return next((Path(h)/"bin"/exe for h in homes if h and (Path(h)/"bin"/exe).is_file()),shutil.which(name) or name)
    def jar(supplied,pattern):
        caches=[ROOT/".gradle",ROOT.parent.parent/".gradle",Path(os.getenv("GRADLE_USER_HOME",Path.home()/".gradle"))]
        path=supplied or next((p for c in caches for p in c.glob("caches/modules-2/files-2.1/"+pattern)),None)
        require(path and path.is_file(),"Missing local jar "+pattern)
        return str(path)
    cp=os.pathsep.join((jar(args.gson,"com.google.code.gson/gson/*/*/gson-2.10.1.jar"),
                        jar(args.slf4j,"org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar")))
    files=["ValleyRoute","ValleyBanks","RouteExperiment","EdgeExperiment","EdgeFlowBridge"]
    if "I" in modes:
        files.append("ValleyInset")
    if "K" in modes:
        files.append("ContourBanks")
    src=[*SOURCES,*(HERE/(name+".java") for name in files)]
    hashes={f.relative_to(ROOT).as_posix():sha(f) for f in [*src,HERE/"run_routes.py",
            HERE/"run_edges.py",HERE.parent/"run_bank_sim.py"]}
    bridge=tmp/"ValleyFlowBridge.java"
    bridge.write_text(BRIDGE,encoding="utf8")
    # One private compilation copy advances the same algorithm a single update.
    # The untouched original is compiled alongside and checked cell by cell.
    fast=tmp/"EdgeWaterSteps.java"
    code=(HERE.parent/"BankFlowSimulation.java").read_text(encoding="utf8")
    require(code.count("step<20;step++")==1,"Solver batch size changed")
    fast.write_text(code.replace("BankFlowSimulation","EdgeWaterSteps").replace("step<20;step++","step<1;step++"),
                    encoding="utf8")
    dest=tmp/"scenes.json"
    subprocess.run([binary("javac"),"-proc:none","--release","21","-encoding","UTF-8","-cp",cp,
                    "-d",tmp,*src,bridge,fast],check=True)
    subprocess.run([binary("java"),"-cp",str(tmp)+os.pathsep+cp,"EdgeExperiment",dest,modes],check=True)
    require(all(sha(ROOT/p)==h for p,h in hashes.items()),"Inputs changed")
    return json.loads(dest.read_bytes()),hashes


def check_previous(old,now,label):
    diff=[key for key,val in old.items() if now.get(key)!=val]
    require(not diff,f"Changed reference F {label} {diff}")


def totals(rows,modes):
    output={}
    for mode in modes:
        entries=[r["metrics"][mode] for r in rows]
        trace=[sum(m["sampleWet"+str(i)] for m in entries) for i in range(81)]
        totals={k:sum(m[k] for m in entries) for k in entries[0]
                if not k.startswith("sampleWet") and k not in ("firstLeakTick","wetBanksPeakTick")
                and not k.endswith("Mean") and k!="meanDetour"}
        for key in ("maxDepth","maxDetour","routeShiftMax","sourceDropMax","aboveGroundMax","bankGapMax",
                    "longestBankStep","longestWall","longestSettledBankStep","longestRaisedBank","longestDryCliff"):
            totals[key]=max(m[key] for m in entries)
        for key in ("groundGapMean","settledGapMean"):
            totals[key]=sum(m[key]*m["riverColumns"] for m in entries)/totals["riverColumns"]
        totals["minDepth"]=min(m["minDepth"] for m in entries)
        totals["wetBanksPeak"]=max(trace)
        totals["wetBanksPeakTick"]=trace.index(max(trace))*5
        totals["wetTrials"]=sum(m["wetBanksPeak"]>0 for m in entries)
        totals["wetTrace"]=trace
        output[mode]=totals
    return output


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,default=OUTPUT)
    parser.add_argument("--previous",type=Path,default=PRIOR)
    parser.add_argument("--core",action="store_true",help="Only F, U, G and H")
    for opt in ("java-home","gson","slf4j"):
        parser.add_argument("--"+opt,type=Path)
    args=parser.parse_args()
    modes="FUGH" if args.core else "FUGHIKL"
    out=args.output/"core" if args.core else args.output
    out.mkdir(parents=True,exist_ok=True)
    old=args.previous/"scenes.json"
    report=json.loads((args.previous/"results.json").read_bytes())
    require(sha(old)==report["scenesSha256"],"Valley experiment hash mismatch")
    with tempfile.TemporaryDirectory(dir=out,prefix="edge-") as tmp:
        raw,hashes=run(args,modes,Path(tmp))
    original=json.loads(old.read_bytes())["scenes"]
    rows=[]
    variants=raw.pop("variations")
    require(len(original)==len(raw["scenes"])==6 and len(variants)==12,"Missing experiments")
    for prev,scene in zip(original,raw["scenes"]):
        require(prev["id"]==scene["id"] and prev["ground"]==scene["ground"],"Wrong previous site")
        f=scene["variants"]["F"]
        check_previous({k:v for k,v in prev["variants"]["F"].items() if k!="metrics"},f,scene["id"])
        rows.append(dict(id=scene["id"],version=0,channelWidth=5,
                         metrics={key:v["metrics"] for key,v in scene["variants"].items()}))
    allrows=rows+variants
    for before,row in zip(report["scenes"]+report["variations"],allrows):
        require(before["id"]==row["id"] and before["version"]==row["version"],"Wrong trial")
        check_previous(before["metrics"]["F"],row["metrics"]["F"],row["id"])
        for key,m in row["metrics"].items():
            require(not m["addedWalls"],"Unexpected wall")
            require(m["restoredSources"]+m["restoredFlow"]==m["reachedOldLevel"],"Refill accounting")
            if key in "GH":
                require(m["loweredColumns"]==m["selectedColumns"],"Target count")
    dest=out/"scenes.json"
    dest.write_bytes((json.dumps(raw,ensure_ascii=False,separators=(",",":"))+"\n").encode())
    result={"schema":1,"sources":hashes,"scenesSha256":sha(dest),"previousF":sha(old),
            "matchedF":len(allrows),"modes":modes,"scenes":rows,"variations":variants,
            "totals":{"main":totals(rows,modes),"all":totals(allrows,modes)},
            "model":["Same 18 synthetic routes and F policy as the prior comparison. No added wall pass.",
                     "G/H lower only edge columns beside F dry changes. G keeps beds. H lowers beds with sources.",
                     "The display uses 20 updates. At0,20,40,60,80 correspond to roughly 0,100,200,300,400 ticks.",
                     "Wet peaks count every five ticks. Positive 8 is a source, negative 8 falling, 1-7 moving.",
                     "For a shifted section, old height means the same column rank in the reference section.",
                     "No game, native tick scheduling, caves or velocity simulation."]}
    (out/"results.json").write_text(json.dumps(result,indent=2)+"\n",encoding="utf8")
    print("Matched 18 prior F trials",result["scenesSha256"])
    fields="selectedColumns loweredColumns reachedOldLevel restoredSources restoredFlow wetBanks wetBanksAt80 wetBanksPeak wetTrials disconnectedAt80 insetFailed".split()
    print(*fields)
    for k,m in result["totals"]["all"].items():print(k,*(m[f] for f in fields))


if __name__=="__main__":
    main()
