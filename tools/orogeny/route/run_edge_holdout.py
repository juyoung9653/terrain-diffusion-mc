"""Test the frozen F and K policies on 30 distinct terrain inputs, without a game."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from run_edges import BRIDGE, HERE, ROOT, SOURCES, require, sha, totals


def compute(args,tmp):
    homes=[args.java_home,os.getenv("JAVA_HOME"),Path(os.getenv("APPDATA","."))/"PrismLauncher/java/java-runtime-delta"]
    def executable(name):
        exe=name+(".exe" if os.name=="nt" else "")
        return next((Path(h)/"bin"/exe for h in homes if h and (Path(h)/"bin"/exe).is_file()),shutil.which(name) or name)
    def jar(given,pattern):
        caches=[ROOT/".gradle",ROOT.parent.parent/".gradle",Path(os.getenv("GRADLE_USER_HOME",Path.home()/".gradle"))]
        path=given or next((p for c in caches for p in c.glob("caches/modules-2/files-2.1/"+pattern)),None)
        require(path and path.is_file(),"Missing local jar "+pattern)
        return str(path)
    cp=os.pathsep.join((jar(args.gson,"com.google.code.gson/gson/*/*/gson-2.10.1.jar"),
                        jar(args.slf4j,"org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar")))
    files=("ValleyRoute","ValleyBanks","RouteExperiment","EdgeExperiment","EdgeFlowBridge","ContourBanks","EdgeHoldout")
    src=[*SOURCES,*(HERE/(name+".java") for name in files)]
    scripts=[HERE/"run_routes.py",HERE/"run_edges.py",HERE/"run_edge_holdout.py",HERE.parent/"run_bank_sim.py"]
    hashes={f.relative_to(ROOT).as_posix():sha(f) for f in [*src,*scripts]}
    bridge=tmp/"ValleyFlowBridge.java"
    bridge.write_text(BRIDGE,encoding="utf8")
    fast=tmp/"EdgeWaterSteps.java"
    code=(HERE.parent/"BankFlowSimulation.java").read_text(encoding="utf8")
    require(code.count("step<20;step++")==1,"Solver batch size changed")
    fast.write_text(code.replace("BankFlowSimulation","EdgeWaterSteps").replace("step<20;step++","step<1;step++"),
                    encoding="utf8")
    dest=tmp/"holdout.json"
    subprocess.run([executable("javac"),"-proc:none","--release","21","-encoding","UTF-8","-cp",cp,
                    "-d",tmp,*src,bridge,fast],check=True)
    subprocess.run([executable("java"),"-cp",str(tmp)+os.pathsep+cp,"EdgeHoldout",dest],check=True)
    require(all(sha(ROOT/p)==h for p,h in hashes.items()),"Inputs changed")
    return json.loads(dest.read_bytes()),hashes


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,default=ROOT/"build/edge-sim/holdout.json")
    for opt in ("java-home","gson","slf4j"):
        parser.add_argument("--"+opt,type=Path)
    args=parser.parse_args()
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent,prefix="holdout-") as tmp:
        rows,hashes=compute(args,Path(tmp))
    expected={(site,v) for site in ("valley","ridge","basin","hollow","rolling") for v in range(3,9)}
    require(len(rows)==len({r["groundSha256"] for r in rows})==30
            and {(r["id"],r["phase"]) for r in rows}==expected,"Holdout coverage")
    issues=[]
    for r in rows:
        a,b=(r["metrics"][m] for m in "FK")
        for k in ("riverColumns","fullBedCut","sourceBlocks","routeLength","movedSections","groundGapMean"):
            require(a[k]==b[k],"Inconsistent route "+k)
        for mode,m in r["metrics"].items():
            require(m["riverColumns"]==r["channelWidth"]*96 and m["endpointChanges"]==0
                    and m["minDepth"]==m["maxDepth"]==3 and not m["addedWalls"],"Fixture mismatch")
            problems={k:m[k] for k in ("wetBanksPeak","disconnectedAt0","disconnectedAt20","disconnectedAt40",
                      "disconnectedAt60","disconnectedAt80","uphillSteps","settledUphillSteps",
                      "settledUphillStepsAt80") if m[k]}
            if problems:
                issues.append({"id":r["id"],"phase":r["phase"],"mode":mode,"observations":problems})
    summary=totals(rows,"FK")
    paired={}
    for key in ("bankCuts","bankFill","longestRaisedBank","higherDrySteps","settledBankGap2","totalEarthwork"):
        changes=[r["metrics"]["K"][key]-r["metrics"]["F"][key] for r in rows]
        paired[key]={"lower":sum(x<0 for x in changes),"equal":changes.count(0),"higher":sum(x>0 for x in changes)}
    result={"schema":1,"sources":hashes,"count":len(rows),"totals":summary,"paired":paired,
            "observations":issues,"trials":rows,
            "limitations":["Different terrain from the initial 18 trials, same water model and synchronous update order.",
                           "Every fifth tick through 400 for outside water. Connectivity sampled at 0/100/200/300/400.",
                           "Height and dry-bank geometry only. No world, scheduled ticks, vegetation or caves."]}
    args.output.write_text(json.dumps(result,indent=2)+"\n",encoding="utf8")
    print("30 distinct holdouts. Observations:",issues)
    keys="riverColumns wetTrials wetBanksPeak disconnectedAt80 uphillSteps settledUphillSteps higherDrySteps bankGap2 settledBankGap2 bankCuts bankFill longestRaisedBank totalEarthwork".split()
    print(*keys)
    for k,m in summary.items():
        print(k,*(m[f] for f in keys))


if __name__=="__main__":
    main()
