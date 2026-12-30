"""Compile only the Orogeny plan and the offline bank simulator. No game or Gradle."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
HYDRO = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc/hydrology"
DEFAULT_HISTORY = ROOT.parent / "og-release/build/structure-density"
DEFAULT_OUTPUT = ROOT / "build/bank-sim"
SOURCES = [HYDRO / name for name in ("OrogenyWaterTile.java", "OrogenySpillPolicy.java", "OrogenyPlainPolicy.java","RiverCarver.java",
                                     "OrogenyContourBanks.java", "OrogenyValleyRoute.java", "RiverMap.java", "RiverService.java", "DrainageNetwork.java")]
SOURCES += [HYDRO.parent / "pipeline/FastNoiseLite.java", HERE / "BankFlowSimulation.java"]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def history(directory, lower):
    evidence = json.loads((directory / "validation-evidence.json").read_text(encoding="utf-8"))
    receipt = directory / "world/orogeny-audit.json"
    require(evidence["success"] and evidence["processExit"] == 0 and evidence["probeStatus"] == "success"
            and evidence["receipt"].replace("\\", "/") == "world/orogeny-audit.json"
            and evidence["receiptSha256"] == sha(receipt), f"Unverified server receipt in {directory.name}")
    obs = json.loads(receipt.read_text(encoding="utf-8"))
    require(obs["status"] == "success" and obs["phase"] == "post_native_water_settlement"
            and obs["lower"] is lower and obs["streams"] is False
            and obs["endTick"]-obs["startTick"] == 100 and obs["tickable"] > 0, "Wrong settlement window")
    return {**{k: obs[k] for k in ("seed", "scale", "controlChunk", "startTick", "endTick")},
            "sourceFingerprint": evidence["sourceFingerprint"], "sha256": sha(receipt),
            "fixture": directory.name, "before": obs["controlBeforeTicks"], "after": obs["controlAfterTicks"]}


def compare(scenes, observed):
    flume = next(sc for sc in scenes if sc["id"] == "control")
    results = []
    for mode in ("A", "B"):
        for phase in ("before", "after"):
            actual = observed[mode][phase]
            model = flume["variants"][mode][phase]
            require(len(actual) == len(model) == 3, "Missing flume")
            for i, (row, sim) in enumerate(zip(actual, model)):
                require(row["drop"] == sim["drop"] == i, "Flume order changed")
                # Audit addedWalls counts only the four positions at the original
                # surface. The scene metric counts every added block at all heights.
                fields = ("water", "bed", "addedWalls", "wetBanks", "rechargedAbove", "missing")
                results.append({"mode": mode, "phase": phase, "drop": i,
                                "observed": {k: row[k] for k in fields},
                                "simulated": {k: sim[k] for k in fields},
                                "differences": [k for k in fields if row[k] != sim[k]]})
    return results


def nearby_water(sc, sources, start, original, plain=None):
    """Connected pressure from the old reach (6) or the plain policy (12)."""
    pending, seen = {start}, {start}
    highest = sources[start] if plain is None else (plain[start] if plain[start] is not None else -32768)
    width = sc["width"]
    for _ in range(6 if plain is None else 12):
        next_cells = set()
        for i in pending:
            for j in (i-1,i+1,i-width,i+width):
                if (0 <= j < len(sources) and j not in seen and sources[j] is not None
                        and abs(i % width - j % width) <= 1):
                    if plain is None or plain[j] is not None:
                        highest = max(highest,sources[j] if plain is None else plain[j])
                    if highest >= original:
                        return original
                    next_cells.add(j)
                    seen.add(j)
        pending = next_cells
    return highest


def check_geometry(sc):
    n = sc["width"] * sc["depth"]
    require(len(sc["ground"]) == n, "Ground dimensions")
    a = sc["variants"]["A"]
    for key, v in sc["variants"].items():
        for field in ("bed", "source", "wall", "wallBase", "flow", "flowLevel"):
            require(len(v[field]) == n, f"{sc['id']} {key} {field} dimensions")
        m = v["metrics"]
        check = dict(addedWalls=0, wetBanks=0, cutBlocks=0, bankCuts=0, movedColumns=0, rechargedAbove=0,
                     bankFill=0, channelFill=0, fullBedCut=0, bedRestored=0, raisedColumns=0, sourceRiseMax=0,
                     priorBankCuts=0, extraBankCuts=0, bankRestored=0, plainColumns=0,
                     fillColumns=0, fillHeightMax=0, fillReachMax=0,
                     riverColumns=0, groundGapTotal=0, groundGap2=0, groundGapMax=0, aboveGround=0, belowGround=0,
                     bankEdges=0, bankGapTotal=0, bankGap2=0, bankGapMax=0, rawBankGapTotal=0, rawBankGap2=0,
                     settledGapTotal=0, settledGap2=0, settledGapMax=0,
                     settledBankGapTotal=0, settledBankGap2=0, settledBankGapMax=0,
                     sourceBlocks=0, bedDropMax=0, sourceDropMax=0,
                     higherBankEdges=0, extraBankRiseMax=0, higherDrySteps=0, extraDryRiseMax=0)
        ground = sc["ground"]
        wet_coords = [(j%sc["width"],j//sc["width"]) for j,y in enumerate(v["source"]) if y is not None]
        floor = [top if top is not None else base for top,base in zip(v["wall"],v["bed"])]
        for i in range(n):
            bed, source, wall, lo, flow, level = [v[k][i] for k in ("bed","source","wall","wallBase","flow","flowLevel")]
            require((source is None) == (a["source"][i] is None), "Channel extent changed")
            if wall is not None:
                require(source is None and bed < lo <= wall, "Invalid wall base")
                check["addedWalls"] += wall - lo + 1
            if flow is not None:
                require(flow > max(y for y in (bed, source, wall) if y is not None)
                        and 1 <= level <= 8, "Invalid flow")
                check["wetBanks"] += source is None
                check["rechargedAbove"] += source is not None and source < a["source"][i]
            if source is not None:
                delta = a["source"][i] - source
                require((delta>=0 or key=="D") and delta<=4 and source>bed
                        and a["bed"][i]-bed==delta, "Depth mismatch")
                check["cutBlocks"] += max(0,delta)
                check["fullBedCut"] += max(0,ground[i]-bed)
                check["channelFill"] += max(0,bed-ground[i])
                check["bedRestored"] += max(0,-delta)
                check["raisedColumns"] += delta<0
                check["sourceRiseMax"] = max(check["sourceRiseMax"],-delta)
                check["riverColumns"] += 1
                check["plainColumns"] += key=="D" and v["plainTop"][i] is not None
                check["aboveGround"] += source>ground[i]
                check["belowGround"] += source<ground[i]
                for prefix,h in (("groundGap",source),("settledGap",flow if flow is not None else source)):
                    gap = abs(ground[i]-h)
                    check[prefix+"Total"] += gap
                    check[prefix+"2"] += gap>=2
                    check[prefix+"Max"] = max(check[prefix+"Max"],gap)
                check["movedColumns"] += delta != 0
                check["sourceBlocks"] += source - bed
                check["bedDropMax"] = check["sourceDropMax"] = max(delta, check["bedDropMax"])
            else:
                check["bankCuts"] += max(0,ground[i]-bed)
                check["bankFill"] += max(0,bed-ground[i])
                check["priorBankCuts"] += max(0,ground[i]-a["bed"][i])
                check["extraBankCuts"] += max(0,a["bed"][i]-bed)
                check["bankRestored"] += max(0,min(ground[i],bed)-a["bed"][i])
                x,z = i % sc["width"],i // sc["width"]
                soil = max(0,bed-ground[i])+(wall-lo+1 if wall is not None else 0)
                if soil:
                    check["fillColumns"] += 1
                    check["fillHeightMax"] = max(check["fillHeightMax"],soil)
                    nearest = min(abs(x-c)+abs(z-r) for c,r in wet_coords)
                    check["fillReachMax"] = max(check["fillReachMax"],nearest)
                seal = set()
                for dx,dz in ((-1,0),(1,0),(0,1),(0,-1)):
                    if not (0 <= x+dx < sc["width"] and 0 <= z+dz < sc["depth"]):
                        continue
                    j = i + dx + dz*sc["width"]
                    water = v["source"][j]
                    if water is None:
                        if j<i:
                            continue
                        before,after = abs(ground[i]-ground[j]),abs(floor[i]-floor[j])
                        check["higherDrySteps"] += after>max(1,before)
                        check["extraDryRiseMax"] = max(check["extraDryRiseMax"], after-before)
                    else:
                        before,after = max(0,ground[i]-a["source"][j]),max(0,floor[i]-water)
                        gap = abs(floor[i]-water)
                        visible = abs(floor[i]-(v["flow"][j] if v["flow"][j] is not None else water))
                        check["settledBankGapTotal"] += visible
                        check["settledBankGap2"] += visible>=2
                        check["settledBankGapMax"] = max(check["settledBankGapMax"],visible)
                        check["bankEdges"] += 1
                        check["bankGapTotal"] += gap
                        check["bankGap2"] += gap>=2
                        check["bankGapMax"] = max(check["bankGapMax"],gap)
                        check["rawBankGapTotal"] += abs(ground[i]-water)
                        check["rawBankGap2"] += abs(ground[i]-water)>=2
                        check["higherBankEdges"] += after>max(1,before)
                        check["extraBankRiseMax"] = max(check["extraBankRiseMax"],after-before)
                        if key!="B" or water == a["source"][j]:
                            low = max(bed+1,v["bed"][j]+(key in ("C","D")))
                            top = water
                            if key in ("C","D") and water < a["source"][j]:
                                top = nearby_water(sc,v["source"],j,a["source"][j])
                            if key=="D" and sc["id"] not in ("mouth","lake"):
                                top = max(top,nearby_water(sc,v["source"],j,32767,v["plainTop"]))
                            seal.update(range(low,top+1))
                require(seal==(set() if wall is None else set(range(lo,wall+1))),
                        f"Seal differs from writer in {sc['id']} {key} at {i}")
        check["fillBlocks"] = check["bankFill"]+check["addedWalls"]+check["channelFill"]
        for prefix in ("groundGap","settledGap","bankGap","rawBankGap","settledBankGap"):
            ncol = check["riverColumns" if prefix in ("groundGap","settledGap") else "bankEdges"]
            check[prefix+"Mean"] = check[prefix+"Total"]/ncol
        diff = {k:(m[k],v) for k,v in check.items() if m[k]!=v}
        require(not diff, f"Viewer metric mismatch {sc['id']} {key}: {diff}")


def compare_previous(directory, scenes, variations):
    """Ensure the new comparisons keep every geometry field from the old fixtures."""
    src = directory/"scenes.json"
    if not src.is_file():
        return None
    previous = json.loads((directory/"results.json").read_bytes())
    require(previous["scenesSha256"]==sha(src),"Previous results do not match previous scenes")
    old = json.loads(src.read_bytes())["scenes"]
    require(len(old)==16 and len(previous["variations"])==432,"Wrong previous experiment")
    for base,scene in zip(old,scenes):
        require(all(scene[k]==v for k,v in base.items() if k!="variants"), "Different original ground")
        for key,v in base["variants"].items():
            trial = scene["variants"][key]
            require(all(trial[k]==val for k,val in v.items() if k!="metrics")
                    and all(trial["metrics"][k]==val for k,val in v["metrics"].items()),
                    f"Previous {base['id']} {key} changed")
    for base,row in zip(previous["variations"],variations):
        require(all(row[k]==v for k,v in base.items() if k!="metrics")
                and all(row["metrics"]["C"][k]==v for k,v in base["metrics"].items()),
                f"Original variation changed {base['id']} {base['seed']}")
    return {"scenesSha256":sha(src),"resultsSha256":sha(directory/"results.json"),
            "matchingScenesABC":len(old),"matchingVariationsC":len(variations)}


def aggregate(rows):
    result = {}
    for mode in "ABCD":
        metrics = [row[mode] for row in rows]
        totals = {k:(max if k.endswith("Max") else sum)(m[k] for m in metrics)
                  for k in metrics[0] if not k.endswith("Mean")}
        for prefix in ("groundGap","settledGap","bankGap","rawBankGap","settledBankGap"):
            n = totals["riverColumns" if prefix in ("groundGap","settledGap") else "bankEdges"]
            totals[prefix+"Mean"] = totals[prefix+"Total"]/n
        result[mode] = totals
    return result


def paired_changes(rows):
    """Sign of D minus C for each fixture, alongside weighted totals."""
    keys = ("groundGapTotal","groundGap2","groundGapMax","settledGapTotal","bankGap2","settledBankGap2",
            "higherDrySteps","cutBlocks","bankCuts","fullBedCut","fillBlocks","addedWalls")
    out = {}
    for key in keys:
        delta = [r["D"][key]-r["C"][key] for r in rows]
        out[key] = {"less":sum(x<0 for x in delta),"equal":delta.count(0),"more":sum(x>0 for x in delta)}
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--history", type=Path, default=DEFAULT_HISTORY)
    parser.add_argument("--previous", type=Path, default=ROOT.parent/"og-bank/build/bank-sim")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--gson", type=Path)
    parser.add_argument("--slf4j", type=Path)
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    obs = {"A": history(args.history/"og2a", False), "B": history(args.history/"og2b", True)}
    require(all(obs["A"][k] == obs["B"][k] for k in ("controlChunk", "seed", "scale", "sourceFingerprint")),
            "Mismatched A and B server fixtures")
    require(obs["A"]["scale"] == 5 and all(row["originalWater"] == 1720 and row["originalBed"] == 1719
            for values in obs.values() for row in values["before"]), "Different control setup")
    homes = [args.java_home, os.getenv("JAVA_HOME"),
             Path(os.getenv("APPDATA","."))/"PrismLauncher/java/java-runtime-delta"]
    def binary(name):
        suffix = ".exe" if os.name=="nt" else ""
        return next((Path(h)/"bin"/(name+suffix) for h in homes if h and
                     (Path(h)/"bin"/(name+suffix)).is_file()), shutil.which(name) or name)
    caches = [ROOT/".gradle", ROOT.parent.parent/".gradle", Path(os.getenv("GRADLE_USER_HOME",Path.home()/".gradle"))]
    gson = args.gson or next((p for cache in caches for p in cache.glob(
        "caches/modules-2/files-2.1/com.google.code.gson/gson/*/*/gson-2.10.1.jar")), None)
    require(gson and gson.is_file(), "Supply --gson with a local Gson jar")
    slf4j = args.slf4j or next((p for cache in caches for p in cache.glob(
        "caches/modules-2/files-2.1/org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar")), None)
    require(slf4j and slf4j.is_file(),"Supply --slf4j with a local slf4j-api jar")
    jars = os.pathsep.join(map(str,(gson,slf4j)))
    args.output.mkdir(parents=True,exist_ok=True)
    writer = HYDRO.parent / "world/river/OrogenyRiverWaterPlacer.java"
    hashes={str(p.relative_to(ROOT).as_posix()):sha(p) for p in [*SOURCES,writer,Path(__file__).resolve()]}
    with tempfile.TemporaryDirectory(prefix="bank-", dir=args.output) as work:
        dest = Path(work)/"scenes.json"
        subprocess.run([binary("javac"),"-proc:none","--release","21","-encoding","UTF-8","-cp",jars,
                        "-d",work,*SOURCES],check=True)
        subprocess.run([binary("java"),"-cp",work+os.pathsep+jars,
                        "com.github.xandergos.terraindiffusionmc.hydrology.BankFlowSimulation",dest,"1720",
                        *(str(v*16) for v in obs["A"]["controlChunk"])],check=True)
        require(all(sha(ROOT/p)==digest for p,digest in hashes.items()),"Inputs changed during execution")
        raw = json.loads(dest.read_text(encoding="utf-8"))
        variations = raw.pop("variations")
        extra = raw.pop("holdout")
        holdout = [r for r in extra if not r["shortNotch"]]
        narrow = [r for r in extra if r["shortNotch"]]
        thresholds = raw.pop("thresholds")
        targets = ("single","wide","bend","slope","widen","thin","broad25","broad33","shallow")
        require(len(variations)==432 and {(v["id"],v["seed"]) for v in variations}==
                {(name,seed) for name in targets for seed in range(1,49)}, "Missing variation")
        def geometries(rows):
            return {(v["id"],v["start"],v["length"],v["drop"]) for v in rows}
        require(len(holdout)==len(geometries(holdout))==1008
                and not geometries(holdout).intersection(geometries(variations))
                and all(sum(v["id"]==name for v in holdout)==112 for name in targets)
                and all(v["seed"]>48 for v in holdout), "Duplicated or missing independent cases")
        require(len(narrow)==72 and not geometries(narrow).intersection(geometries(variations+holdout))
                and {(r["id"],r["length"],r["drop"]) for r in narrow}==
                    {(name,length,drop) for name in targets for length in (1,2) for drop in (1,2,3,4)},
                "Incomplete short notch tests")
        scenes = raw["scenes"]
        require(len(scenes)==23 and all(set(s["variants"])==set("ABCD") for s in scenes),"Missing scenes")
        previous = compare_previous(args.previous,scenes,variations)
        for scene in scenes:
            check_geometry(scene)
        results = compare(scenes,obs)
        require(not any(r["differences"] for r in results), "Control mismatch: "+str([r for r in results if r["differences"]]))
        payload = (json.dumps(raw,ensure_ascii=False,sort_keys=True,separators=(",",":"))+"\n").encode()
        dest.write_bytes(payload)
        dest.replace(args.output/"scenes.json")
    summary = {s["id"]:{k:v["metrics"] for k,v in s["variants"].items()} for s in scenes}
    counts = ("wetBanks","disconnected","wetBanksAt40","wetBanksAt60","wetBanksAt80","disconnectedAt80")
    failures = {key:[s for s,m in summary.items() if any(m[key][k] for k in counts)] for key in "ABCD"}
    trial_summary = {key:{name:{k:sum(bool(v["metrics"][key][k]) for v in variations if v["id"]==name)
                           for k in (*counts,"addedWalls","bankFill")} for name in targets} for key in "ABCD"}
    trial_failures = [(key,name) for key in "CD" for name,group in trial_summary[key].items()
                      if any(group[k] for k in counts)]
    holdout_failures = [(r["id"],r["seed"]) for r in holdout if any(r["metrics"]["D"][k] for k in counts)]
    holdout_counts = {k:sum(bool(r["metrics"]["D"][k]) for r in holdout) for k in counts}
    narrow_failures = [(r["id"],r["seed"]) for r in narrow if any(r["metrics"]["D"][k] for k in counts)]
    groups = {"original16":list(summary)[:16],"plain6":["flat","notch","widePlain","gentle","carvedPlain","carvedWide"],
              "carved":["carvedPlain","carvedWide"],"all":list(summary)}
    batches = {name:[summary[s] for s in ids] for name,ids in groups.items()}
    batches["variations"] = [row["metrics"] for row in variations]
    totals = {name:aggregate(rows) for name,rows in batches.items()}
    paired = {name:paired_changes(rows) for name,rows in batches.items()}
    report = {"schema":1, "sources":hashes, "scenesSha256":sha(args.output/"scenes.json"),
              "rerun":"python -B -X utf8 tools/orogeny/run_bank_sim.py",
              "metricsGuide":{"cutBlocks":"Extra river bed cuts versus A",
                              "groundGap":"Absolute original ground to planned water distance at river cells",
                              "settledGap":"Original ground to highest water after 20 updates at river cells",
                              "bankGap":"Visible dry ground including seals to adjacent source, counted per edge",
                              "settledBankGap":"Dry soil including seals to adjacent highest water after 20 updates",
                              "rawBankGap":"Untouched dry ground to adjacent source, counted per edge",
                              "suffix2":"Cell or edge count with distance >= 2",
                              "fillBlocks":"Dry soil and channel fill above input terrain, plus wall blocks",
                              "fillColumns":"Dry columns receiving soil or a wall",
                              "fillReachMax":"Farthest dry fill from a river column in horizontal face steps",
                              "fillHeightMax":"Most new blocks of soil and wall in a single dry column",
                              "bedRestored":"River bed cut avoided versus A, excluding newly lowered cells",
                              "fullBedCut":"Cut measured from original terrain, including initial channel depth",
                              "priorBankCuts":"Dry terrain cuts in A before bank fit",
                              "extraBankCuts":"Additional dry terrain cuts versus A",
                              "bankRestored":"Dry cuts in A avoided, capped at input ground",
                              "bankCuts":"Dry bank blocks removed before adding seals",
                              "higherBankEdges":"Dry bank above water by >=2 blocks and higher than original relief",
                              "higherDrySteps":"Dry ground step >=2 blocks and steeper than original relief",
                              "extraBankRiseMax":"Largest added dry height above adjacent source, versus input",
                              "extraDryRiseMax":"Largest increase in adjacent dry height difference, versus input"},
              "model":"20 synchronous updates at 5-tick intervals, solid heightfield, initial sources retained",
              "limits":["No server, client, scheduled update ordering, structures, caves, ice or vegetation.",
                        "Only A and B control flumes have live comparisons. No velocity comparison.",
                        "carvedPlain and carvedWide run RiverCarver.apply on synthetic relief and a straight drainage line.",
                        "Seams compare independently fitted padded chunks cut from the same original channel plan.",
                        "Updates 40, 60 and 80 check delayed leaks. The viewer uses update 20.",
                        "Control wall counts sample original water height. Scene counts include all wall blocks."],
              "serverInputs":obs,"comparisons":results,"recomputedInReverseChunkOrder":True,
              "halo":{"A":32,"B":32,"C":64,"D":64},"widthTests":thresholds,
              "previous":previous,"groups":groups,"totals":totals,"pairedDvsC":paired,
              "variationCounts":trial_summary,"variations":variations,
              "additionalD":{"count":len(holdout),"aboveSeed":48,"excludeRepeatedGround":True,
                             "failureCounts":holdout_counts,"failed":holdout_failures,"cases":holdout},
              "shortNotchesD":{"count":len(narrow),"failed":narrow_failures,"cases":narrow},
              "metrics":summary,"leaksOrDisconnected":failures}
    (args.output/"results.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n",encoding="utf8")
    print("Matched",len(results),"control readings of 6 fields. Scenes:",len(scenes),"C/D exceptions:",failures["C"],failures["D"])
    print("Additional D:",len(holdout),"exceptions:",len(holdout_failures),holdout_failures[:15])
    print("Narrow notches:",len(narrow),"exceptions:",len(narrow_failures),narrow_failures[:15])
    for name, modes in summary.items():
        print(name,*(f"{m}:walls={v['addedWalls']},wet={v['wetBanks']},cut={v['cutBlocks']},dryCut={v['bankCuts']},disconnected={v['disconnected']}"
                     for m,v in modes.items()))
    for name,values in trial_summary["D"].items():
        print(name,"of 48",*(k+"="+str(v) for k,v in values.items() if v))
    for name,values in thresholds.items():
        for key,m in values.items():
            print(name,key,"moved",m["movedColumns"],"walls",m["addedWalls"])
            require(not any(m[k] for k in counts),"Width regression "+name)
    require(thresholds["width43"]["C"]["movedColumns"]>0 and thresholds["width43"]["C"]["addedWalls"]==0,
            "Expected fitted 43-block width")
    for name in ("width44","width45"):
        require(thresholds[name]["C"]["movedColumns"]==0 and thresholds[name]["C"]["addedWalls"]==46,
                "Expected original wide-channel seal in "+name)
    require(summary["control"]["C"]["addedWalls"]==0,"A separate channel triggered a seal")
    require(not failures["C"] and not failures["D"] and not trial_failures, "Regression: "+str(trial_failures))
    require(not holdout_failures, "Independent case regression: "+str(holdout_failures[:12]))
    require(not narrow_failures, "Short notch regression: "+str(narrow_failures[:12]))
    require(not any(summary["flat"]["D"][k] for k in ("groundGapMax","cutBlocks","bankCuts","fillBlocks")),
            "A level reach needs no correction")
    for site in ("notch","widePlain","gentle","carvedPlain","carvedWide"):
        row = summary[site]
        require(row["D"]["groundGapTotal"]<row["C"]["groundGapTotal"],"No improvement in "+site)
        require(row["D"]["aboveGround"]==0, "Raised above the plain in "+site)
    for site in groups["carved"]:
        row = summary[site]
        require(row["A"]["bankCuts"]>0 and row["A"]["groundGap2"]>0 and row["D"]["bedRestored"]>0,
                "Upstream excavation absent or unaddressed in "+site)
    require(summary["steepControl"]["D"]["aboveGround"]==0, "Raised above steep terrain")


if __name__ == "__main__":
    main()
