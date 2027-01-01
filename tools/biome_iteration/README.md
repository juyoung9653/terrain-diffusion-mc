# 바이옴 문제 재현과 수정

[검사 선택](../../docs/validation.md#offline-checks) · [사진 검토](../../docs/build.md#player-photo-review) · [습지 사례](../../docs/history.md#습지와-강변)

각 명령은 저장소 최상위 폴더에서 실행합니다.

## Biome fix iteration

1. **Reproduce the report.** Record seed, scale, settings, X/Z, failing block
   and a healthy control that must survive. Inspect saved columns first. Separate
   the water writer, bed writer, vegetation feature and shader appearance. If the
   evidence contradicts the proposed writer, trace generation before editing
   another rule. Keep the original save read-only.
2. **Change one rule, then inspect its diff.** State the expected change and
   what should stay the same before tuning thresholds. Parallelize unrelated
   rule owners; one owner integrates shared math and callers. Use physical
   checks for the shape of the failure, not just total counts: a smaller silt
   patch can still have a checkerboard edge. For coral, keep a living deep reef
   as a positive control. Two disproved explanations are a reason to add
   tracing, not try another threshold.
3. **Get local feedback first.** Run the focused algorithm test, then use
   [the local tools](#저장된-블록과-좌표-확인) to inspect the
   affected and control patches. When new chunks are needed, generate only
   those patches in a disposable fixture first. A saved map can reject a bad
   candidate, but cannot establish scene quality, feature authorship or the
   result of a new JAR that has not generated those chunks. Match the reported world’s river generator and record any omitted mods.
4. **Freeze and review.** Integrate the small patches and their source reviews.
   Run the real modpack, settings, fresh generation and mandatory checks on
   the exact candidate. Prior screenshots are comparison material only. Send
   the combined candidate to the player for visual review; compare findings
   against the baseline to distinguish a regression from an older unrelated
   defect. For a reported bug, use a scoped review: before the first attempt,
   pin the reported sites and positive controls, observable pass conditions,
   reference artifact and measurements, and the authorized round limit. Name
   every required report, control and detail view in the criteria's `siteIds`.
   The scoped capture photographs those sites; it does not add a survey of each
   biome. Use an unscoped plan for changes to overall biome distribution or
   shared generation rules that need that survey. A recheck uses the same
   criteria. Group repeated views of one problem while
   preserving their site references. A material regression outside the report
   needs evidence from the same location before and after the change; record
   older unrelated aesthetic concerns separately. A missing measurement is an
   evidence problem, not proof that terrain code needs another edit.
   Honor the user's review budget and stop condition. Installation
   still uses the [validated installer](../../docs/build.md#builds-and-installation).

Reuse a passing **local** check only when its implementation, inputs and
dependencies are unchanged. A changed generation rule or changed diagnostic
does not inherit an earlier release receipt. Measure improvement by time to
first useful feedback, number of full launches per accepted fix, and whether
known failures and healthy controls are still distinguished. Faster wall time
alone does not establish equivalent quality.

## 저장된 블록과 좌표 확인

[reef-example.json](reef-example.json)
uses the woodland coral report and a real deep reef on the same seed. Plan first:

```powershell
python -B tools/biome_iteration/local.py tools/biome_iteration/reef-example.json
```

To check an already generated, closed world, add `--world WORLD --output NEW_REPORT.json`.
The case runner verifies seed and saved TD scale. It exits 1 for a mismatched
expectation, 2 for insufficient coverage, and 0 when no declared expectation
failed. A material case without an automatic threshold still requires inspecting
its metrics. A passing local check cannot be used with the installer.

After a code change, saved chunks from the old candidate cannot show the new
result. Generate the reported patch **and** control in a fresh disposable
fixture. Example for this case (PowerShell, start in the repo root):

```powershell
python -B tools/build_neoforge.py
python -B tools/chunk_profile/run.py prepare reef-dev-01 --world '새로운 세계 (12)' --td-jar 'neoforge/build/libs/NeoForge-terrain-diffusion-mc-2.3.0-cuda+1.21.1.jar' --without-streams
python -B tools/chunk_profile/run.py run reef-dev-01 --side 1 '--regions=-119,98;-118,98;-60,103'
python -B tools/biome_iteration/local.py tools/biome_iteration/reef-example.json --world build/chunk-profile/reef-dev-01/saves/chunk-profile --output build/biome-iteration/reef-dev-01.json
```

Use a new fixture and output name for each changed candidate. The region list
comes from the plan; omit `--without-streams` when river routing, height, banks,
settled flow, feature order, or an unknown writer could affect the report.
This small native run gives saved-block feedback. It does **not** capture
shader views, prove fluid settlement, call an independent reviewer, or consume
a formal review round. For color, silhouettes or a waterline, inspect a targeted
scene in the disposable candidate before commissioning the full capture.

For custom sediment windows and before/after metrics, use inclusive bounds
`minX,minZ,maxX,maxZ`. Four-neighbor components, 2×2 diagonal contacts and
straight material edges describe different defects. A smaller component alone
does not prove a natural edge.

```powershell
python -B tools/biome_iteration/measure.py --world CANDIDATE --compare BASELINE --patch 'inlet:-1819,1613,-1799,1633' --min-y 48 --max-y 70 --output build/biome-iteration/inlet.json
```

Keep Y bounds appropriate to the question (coral blocks in a bounded volume
versus top substrate in a column); inspect missing, covered and unclassified
columns. An adjacent waterlogged block is not proof of open water clearance.
For existing native column census files, `preview.py` renders a zoomable material
map and records coverage and input hash. Its window arguments are named in X
then Z order: `--window=minX,maxX,minZ,maxZ`.

```powershell
python -B tools/biome_iteration/preview.py --columns COLUMNS.json --window=-1819,-1799,1613,1633 --output build/biome-iteration/inlet-map
```

No existing census is required: render aligned maps directly from two closed
saves with the same seed and scale. This is usually cheaper than starting a
client just to inspect a material boundary:

```powershell
python -B tools/biome_iteration/preview.py --world CANDIDATE --compare-world BASELINE --window=-1819,-1799,1613,1633 --min-y 48 --max-y 70 --output build/biome-iteration/inlet-pair
```

Keep a short note with each candidate: reported and control coordinates,
suspected writer and stage, what would disprove it, source change, inputs,
which mods were omitted, and the first useful result. If a control regresses
or coverage is unknown, investigate locally before spending a review round.
For the frozen candidate, follow the [player photo review](../../docs/build.md#player-photo-review).

To measure a completed run, use `python -B tools/biome_iteration/timing.py FIXTURE`
against its original directory. The report separates world opening, settling,
chunk generation, time to the first screenshot, and the remaining photos.
Missing log markers leave the corresponding duration unknown. For a fixture
made outside Korea, pass its log offset (for example `--log-timezone=+00:00`).
New fixtures also record preparation and verified copy times by directory,
separately from the game process, and report native census and capture times.
The optional diagnostic JVM flag
`-Dchunkprofile.adaptiveCaptureWait=true` can shorten same-site side/detail
waits after 24 clean frames and a full second in the requested camera pose.
The first view and the fallback still wait three seconds. Leave this off for
acceptance until a matched shader/camera comparison shows equivalent quality.

## 물과 바닥 재질이 어긋날 때

Check the final decoration order when a painted substrate returns to dirt:
vanilla `disk_grass` replaces submerged mud with dirt. The old mangrove feature
list ran it after `eco_surface`; keep it out of that wetland. Protect structures by actual piece bounds,
not whole chunks carrying underground structure references. Physical census must
look below lily pads, plants and roots; canopy/surface height is not bed height.
Waterlogged mangrove roots can cover normal buried dirt: distinguish covered
substrate from an exposed water bed before treating it as a material defect.
When checking a suspected shelf, compare neighbouring ground heights across the
bank, then follow that step along the bank. A long run of equal bed heights by
itself measures a flat floor, not a vertical face. Keep water depth, exposed
substrate, and banks hidden by roots separate in the comparison.
For abrupt wetland cuts, compare adjacent raw heights, basin confidence, bank
distance and ecology eligibility. Equal raw heights can diverge at a hard gate;
increasing the maximum lowering alone does not fix that boundary. Optional plan
`terrainTraceSites` (at most eight `x,z` pairs) records full-provider heights and
ecology for diagnosis. This query changes cache warm-up order; omit it from the
final normal-generation acceptance run unless that order is the intended fixture.
If two equal pre-carver surfaces diverge later, the fixture-only JVM property
`td.generation.tracePositions=x,z;x,z` records stage profiles and bounded actual
block writes around sea level without pre-querying terrain. A dry swamp cap can
sit at Y62 when sea level is 63: the cave carver can replace that cap with aquifer
water before ecology paints the bed. Do not attribute the excavation to the last
sediment writer.
The Structory swamp ruin can expose a rectangular dirt bed even where its
rotated `pond1` template has no block at all. Compare the settled block at the
reported Y with the authored positions in every palette, not just the bounding
box. Keep authored air and masonry protected; only empty template space is
eligible for the wet sediment pass. Keep the conservative box for unknown pieces.
For a dirt-to-mud step inside one stable basin, compare neighbouring drainage
and slope admission before changing the bank palette. In the November 19
freshwater transect at Z=2637, both original Y60/Y64 steps had equal raw
boundary height (65) and water plane (63) on either side. Measure the true
wet/dry edge as well as the two reported columns: a step can disappear simply
because the shoreline moved. Measure saved biome IDs separately from water edges.
In a tidal pool, also check for narrow grass strips with water on **both**
sides. At X2115, Z2806/2808/2810 the high-marine terrain had raw boundaries
64/65/65 and no hummock, but the one-block slopes were 0.180/0.322/0.142.
Only the middle cell stayed dry. Compare the wider physical slope before
adjusting biome selection; use a sustained steep bank as a control. A line of
equal heights inside a forest does not measure a strip surrounded by water.
In particular, an owner margin must use the same continuous habitat strength as
its basin core: the former full-strength margin cut produced a four-block drop
beside an unchanged core at nearly equal wetness. `td.wetland.shapeTracePositions`
logs selected columns during ordinary shaping without triggering the diagnostic
provider pre-query; use it when generation order must remain unchanged.
Do not prescribe a continuous coarse-dirt strip at a fixed height above water:
that highlights ordinary block slopes as artificial perimeter paths. Keep dry
banks on their existing climate palette. Coastal sediment and lily suitability
share the same immutable habitat field; local relief must use converted Minecraft
heights with the active scale/profile, not raw pipeline metres.

At a pale sea-level pool in riparian forest, the water and bed can have
different writers: at `-1508,1651` the vanilla cave carver flooded a grass cap
over dirt. Restrict marine sediment to the vicinity of pre-shaping ocean
columns; on inland wetland soil a thin sand veneer does not prove a mineral
shore. Inspect the settled bed as well as the water. Pass `generationTraceSites`
(up to eight x/z pairs) in the review plan to record normal stage writes and
wetland shaping without an extra provider query. Review windows must start at
chunk minima and end at inclusive chunk maxima.

For a saved shore report with a frozen `reviewScope`, measure the new native
save against the original baseline bundle's fixed windows before packaging:
`python -B tools/biome_iteration/shore_check.py FIXTURE BASELINE_BUNDLE CANDIDATE_FACTS`.
Supply `--scope-facts CANDIDATE_FACTS` to `bundle.py`. Reuse the same baseline
facts for both rounds. Report an out-of-scope regression only when the candidate
image and a changed measurement at that same site support it. Keep other
observations as advice; request missing evidence separately from a product fix.
