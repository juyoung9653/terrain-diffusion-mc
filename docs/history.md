# 이전 실험과 재현 기록

[처음으로](../README.md) · [현재 검사 절차](validation.md) · [현재 설치 기준](build.md)

이 문서는 당시 시드, 모드 버전, 판정과 측정값을 보존합니다. `build/`에 있는 파일은 해당 PC의 로컬 기록입니다.
지금 쓰는 모드에 아래 설정이나 예전 승인 절차를 적용하지 마세요.

- [습지와 강변](#습지와-강변) · [지하 지형과 물길](#지하-지형과-물길) · [청크 생성](#청크-생성)
- [이전 사진 검토 방식](#independent-biome-realism-review) · [저장 공간 정리](#local-c-drive-cache-cleanup-2026-11-13)
- 이전 강 모드의 [버전과 실측값](../tools/streams_probe/profiles.md) · [재현 방법](../tools/streams_probe/README.md)

## 습지와 강변

### 습지 경계와 강 합류부

The `wetland-coherence-fix-20261115` comparison sampled 262,144 points in four
fixed 1024-square-block windows. In the freshwater window, the largest connected
swamp grew from 96 to 2,896 block² and riparian forest from 208 to 1,920 block²;
the 90th-percentile adjacent wetness change fell from 0.497 to 0.126. Mangrove
component areas stayed unchanged. This is a local habitat comparison: different
generation order produced small numerical drift (up to one sampled height block),
so it is not a byte-equivalent terrain or performance comparison. See the
comparison (`build/chunk-profile/wetland-coherence-fix-20261115/wetland-analysis/before-after.png`)
and reviewed evidence (`build/chunk-profile/wetland-coherence-fix-20261115/reviewed-evidence.json`).

When investigating a river crossing a perched marsh, read the full column from
the bed through both water surfaces. A Streams block is flowing water; an air gap
or dirt cap can sit between it and a higher vanilla source. Compare the native
river feature's input and output before checking the settled save. For a blunt
end, follow the saved segments downstream to the actual terminal: the visible
water wall can be several blocks upstream of it.

For the November 21 reed-marsh report, reproduce with the player's **copied**
V14 routing cache in a fresh fixture. Rebuilding that cache with the same seed
moved the channel away from the reported bank. Count detached soil in the saved
world and inspect its silhouette separately: a supported column can still look
like a spire. Check the settled surface as well as feature completion; a nearby
elevated stream source can refill the terminal after the carver returns.
At the reported tip, trace the adjacent source column `(912,559)`, not only
the terminal centre `(912,560)`. Streams 2.17.3 places a source above the
planned channel, then its bank helper lines the four blocks beneath it with
cobblestone. Later flowing blocks around the tip are a symptom of that source.
Prepare each candidate clone with `--td-jar`; compare the manifest and the
actual TD JAR in the clone's `mods` directory to the candidate hash. The run
command rebuilds the diagnostic mod, not Terrain Diffusion.
The paired sections (`build/marsh-river-nov21/before-after-r2.png`) and
scoped review (`build/biome-review-marsh-river-nov21-r2-copied/review.json`)
record the remaining stepped banks; this candidate was not visually accepted.
The subsequent R6 experiment graded **connected** pond water to the channel,
retained the divide around separate pools and lowered water beneath a canopy. Check
full fluid properties: waterlogged seagrass is not an open face, and a falling
column beside a high source is not itself a source. Count literal open faces
under trees as well as in open terrain. In the later copied-cache
saved-block comparison (`build/marsh-river-nov21/r6-spatial-physical-after.json`),
the overlap and terminal windows each went from three exposed fluid faces
at least two blocks high to zero. The tip source settled at Y62 and the separate
control pond stayed at Y65. The height maps (`build/marsh-river-nov21/marsh-confluence-r6.png`)
show those measurements. The player's subsequent ground-level view at
`(555,73,227)` revealed long one-block steps that this metric cannot detect.
For crossings, use the original wetland surface **and bed** as the reference:
matching the river's level by lowering the pond is a failure. Check the dry
approach separately against nearby soil banks, excluding trees and vegetation.

In Streams 2.17.3 the saved graph around `(572,224)` runs **north out of**
the pond. The model water level is exclusive; a level of 67 corresponds to
Streams `ColumnPlan.waterSurfaceY=66` and saved water at Y66. Fit the dry
reach before carving and leave the original wet bed alone. The
[fixed outlet check](../tools/biome_iteration/fixed_marsh_outlet.py) tests a
continuous water path through both formerly dry rows. In the save-16
comparison (`build/marsh-river-nov21/paired-reference-vs-r2-final.json`),
all 2,887 originally wet columns in the 96×96 reference area kept their water
and bed heights. The independent review (`build/biome-review-marsh-channel-crossing-nov21-r2/review.json`)
passed the reported crossing, with minor observations about straight bank edges
and sediment. These results describe the fixed sites, not all swamp biomes.

The November 22 screenshots show two distinct edges. At `(668,466)` the
pre-Streams surface was grass at Y69 next to water at Y67; both model columns
had raw boundary 70 and basin distance zero. Distance to a stable basin is
therefore **not** distance to its actual wet edge. At `(928,-146)` the native
Streams plan was *outside the channel* but inside its corridor: it cut Y69
grass to Y67 coarse dirt beside a Y69 pond. At `(932,-152)` the bank helper
wrote grass over modelled pond water even though that column's plan was NONE.
Trace the writer at the destination of a bank write, not just at the channel
centre. Retain the copied player routing cache for this comparison.

Use `tools/biome_iteration/marsh_bank_relief.py --world SAVE --output NEW.json`
for the four fixed windows, including the dry trough-to-pond cross-section.
Compare the original F3 camera views as well: lowering every wall by one still
leaves a straight rim. The distinction between the channel bed and its wider
bank follows the [Procedural Riverscapes cross-sections](https://perso.liris.cnrs.fr/egalin/Articles/2019-riverscapes.pdf)
and [ReTerraForged's separate bank and bed widths](https://github.com/racoonman2/ReTerraForged/blob/1.20.2/common/src/main/java/raccoonman/reterraforged/world/worldgen/rivermap/river/BaseRiverGenerator.java);
their dimensions are not calibration data for these small Minecraft wetlands.

In the matched-route November 22 recheck, visible soil faces at least two
blocks above adjacent water went from 10/2/2/11 in the player's four windows
to 0/0/0/0. The trough at `(928,-146)` rose from Y67 to Y69 beside Y69 water.
The older outlet remained connected across both gates; the isolated pond's
62 wet and 70 dry columns retained their state. These are saved-block checks,
not visual acceptance. At the fourth site the incoming stream remained two
cells wide over X896–906: the visible improvement there came from the bank
profile, not a wider channel. Use the side view alongside the fixed camera
when regenerated trees obscure the second site.

The independent visual review (`build/biome-review-nov22-marsh-bank-r2/review.json`)
returned **revise**: the river notch still ends against aligned grass ledges
and the swamp mouth retains a square opening. The second and third reported
sites meet the repair criteria. The next design question is the **plan-view
outline** of the low shore and its transition into the mouth, not another
reduction in wall height. R1 and R2 were the two rounds of this same report
even though the R2 ledger task name has an `-r2` suffix.

Against R2 in the fresh modpack capture (`build/chunk-profile/nov22-marsh-outline-followup-final-compat/launch-result.json`),
both paired ledges disappeared. The longest low shore at the mouth fell from
11 to 4 blocks, and the longest two-wide band from 11 to 1. The mouth still
has a constriction at X904 before it opens onto the pond. The notch retains
a 6-block flush edge at X669–674, Z470 (target 4), so the frozen physical
criteria (`build/nov22-marsh-metrics/outline-final-comparison.json`) did not all
pass. The old outlet still has a 15-cell path and the isolated pond still has
62 wet cells. For the 2.17.3 mouth guard use `RiverEngine.lakeSurfaceAt(x,z)`
with `Integer.MIN_VALUE` for no lake; the older `lakeAt(x,z)` adapter fails
only when a native column first qualifies for widening.
The independent review (`build/biome-review-nov22-marsh-outline-followup-final-compat-compatible/review.json`)
inspected all 47 images and returned **revise**. The straight shelf by the tree
at the notch and the abrupt width jump from 2 to 15 at the mouth are visible
in the side views. Breaking a long two-wide reach alone does not demonstrate
a gradual transition. Keep the longitudinal width profile and the fixed
player views together when evaluating a future change.

### 폐허와 식생

For the fixed November 17 wetland/ruin sites, the chunk profiler supports
`--wetland-terrain-review` after its requested FULL phases (seed and scale are
guarded). It holds level-31 tickets, verifies block-tick eligibility, observes
100 actual server ticks per 3-by-3 site, records physical snapshots, and waits for
native screenshots before closing. Merely reaching FULL or waiting for inference
to become idle does not establish water settlement. The disposable review world
uses clear daytime lighting. `tools/ecology/analyze_wetland_terrain.py` separately
reads saved FULL blocks without modifying them; use `waterByBiome` for wetland
coverage so nearby ocean water is not counted as newly flooded swamp.

The final `wetland-terrain-nov17-banks-final` full-pipeline client run passed with
289 mods at scale 1. In two saved 256-by-256 windows, water occupied 26.88% of
freshwater-swamp columns and 55.97% of mangrove-swamp columns (nearby ocean
excluded). The three review sites retained source water over measured beds after
100–101 ticking updates; native daytime screenshots were inspected, including the
swamp ruin. These are fixed-site results, not global coverage or all-scale native
validation. See reviewed evidence (`build/wetland-terrain-nov17-review/reviewed-evidence.json`).

The `wetland-breadth-20261117-verified` full-pipeline run passed at scale one
with 289 installed mods. In the inherited freshwater window, swamp covered
35.13% of land and its largest connected component reached 220,592 block².
Reclassifying the historical inputs alone produced the same largest area versus
2,896 block² previously. This is connected valley habitat, not a filled rectangle:
the map-clipped component's approximate interior width is 25 blocks median and
88 maximum. Eight requested FULL chunks also contained 99 shallow mud-bed water
columns, 11 lily pads and four sugar-cane blocks. These are sampled distribution
and physical-block checks, not rendered scenery acceptance or global frequency.
See the reviewed evidence (`build/chunk-profile/wetland-breadth-20261117-verified/reviewed-evidence.json`)
and habitat map (`build/chunk-profile/wetland-breadth-20261117-verified/wetland-analysis/freshwater.png`).

The subsequent player-site reproduction at `3570,2175`, seed
`-2049264310295890081`, found that the installed JAR (`927326e7...`) still used
the old reed-first weights; the tested candidate (`61f29356...`) had not been
installed. In the same 128-by-128-block area, the actual saved world contained
592 freshwater-swamp columns (3.6%); fresh full-pipeline generation with the
candidate and 289 installed mods contained 8,192 (50%) across 64 FULL chunks.
See the saved-biome comparison (`build/wetland-player-nov17/before-after.png`) and
reviewed evidence (`build/wetland-player-nov17/reviewed-evidence.json`).
This compares saved biome coverage, not matched generation order or rendered
scenery. Resource startup errors and shutdown-time Streams prefetch cancellation
are recorded separately from successful requested-chunk measurements.
For recurring reports after an update, compare the installed JAR bytes with the
tested artifact before attributing the symptom to old chunks. A source fix or
development build with an empty validation list is not an installed fix; finish
the validated build/install workflow below and verify the destination hash.
The follow-up `wetland-player-nov17-release` river regression passed after 100
settled ticks on 12 fresh chunks. The validated rebuild retained the tested
candidate bytes and was then installed; the destination hash, previous-version
backup, unrelated mods and original saved region hashes were checked in the
installation receipt (`build/wetland-player-nov17/installation.json`).

The later screenshots at `17647,3406` (mangrove) and `17383,3260`
(freshwater) exposed separate remaining defects: marine habitat reused the
24-block beach context, while mud used independent per-column random rolls.
Marine potential now follows bounded lowland paths from the sea-level terrain
mask, with gradual area exposure and habitat-scale slope; it cannot cross raised
coastal barriers. This is a terrain proxy, not salinity or tidal simulation:
large enclosed below-sea-level lakes remain ambiguous. Mud uses continuous
24/48-block fields while retaining the actual substrate and water exclusions.
In two fresh 128-by-128 windows with the same seed and 289 mods, saved mangrove
coverage increased from 432 to 3,296 columns; its largest connected component
increased from 144 to 2,272 columns (approximate interior width 7 to 25 blocks).
Actual mangrove logs/roots increased from zero to 254/841 blocks. Freshwater
isolated mud columns fell from 475 to 16 and mud/non-mud soil-edge transitions
from 29.0% to 5.1%. These saved-block comparisons do not match player traversal,
generation order or render settings; do not present them as a global minimum
biome size or a hydraulic simulation. See the
before (`build/wetland-screens-nov17/shape-before/summary.json`) and
after (`build/wetland-screens-nov17/shape-after/summary.json`) measurements.
The matching `bab3066b...` JAR subsequently passed the settled river regression,
was installed with the previous `61f29356...` retained, and was opened in a new
`TD-Wetland-Fixed-20261117` preview. Both screenshot sites were also inspected
in the actual Prism client with the user's shaders; see the
installation receipt (`build/wetland-screens-nov17/installation.json`) and
preview review (`build/wetland-screens-nov17/preview-launch.json`).

That earlier mangrove result was still insufficient: its 1,024-block sampled
window had 88 components and only 2.27% mangrove coverage. The raw 2--12-metre
height fade cut through a single Minecraft height band at native scale 1
(16 metres per block). Coastal habitat now uses smoothed height in game blocks,
with full suitability through two blocks, a four-block raw barrier, and bounded
192-block paths from qualifying coastal seeds. Sea exposure is checked at the
seed, so an inland exposure window cannot truncate an otherwise connected path.
These are gameplay habitat dimensions, not a tidal flood-height simulation.
All three `MacroBiomeContext.build` callers (`handlePartial`, `handle1x`, and
`handleUpsampled`) must supply its shared `CONTEXT_PAD`; changing only the full
requests leaves partial biome queries with an undersized halo. Validate both
broad connected extent and the reported coordinate, and inspect saved water
footprints: an increased tiny component or its bounding box alone is not
visual acceptance of a biome-sized swamp.
The follow-up `wetland-complete-nov17-candidate-v2` run measured 512 fresh FULL
chunks with the 289-mod pack. In the saved 256-by-256 mangrove window, the
reported point `17583,3399` moved from an isolated 160-column component to a
42,912-column connected component extending beyond the measurement window;
its distance to that component's edge increased from 0 to 52 blocks. Mangrove
logs increased from 885 to 3,542. The inland freshwater window changed from
70 separate top-water footprints to none; the large coastal water footprint
remained. This demonstrates removal of the repeated excavated pools locally,
not generation of replacement ponds or a global minimum biome size. See the
saved-block comparison (`build/wetland-complete-nov17/review/paired-review.json`).
The matching `e9450e2a...` build passed the settled 100-tick river regression
and was installed through the guarded installer; the prior `bab3066b...` build
was retained. Existing saves and unrelated mods were unchanged. The fresh
`TD-Mangrove-Review-20261117` preview starts at the reported `17583,127,3399`;
see the installation receipt (`build/wetland-complete-nov17/installation.json`).

The fresh `wetland-review-server3` integration run on NeoForge 21.1.264 passed
with 222 installed server-compatible mod JARs, copied world settings and fresh
river caches. Its full-pipeline scan found all four new habitats naturally;
64 columns in four FULL chunks contained 17 mud blocks and 12 tree-log blocks.
The eight mapped structure predicates/placement maps and galleon reservation plan
passed. No explicit structure-start targets were requested, and the sampled
columns contained no water plants: this receipt does not prove every structure
start, aquatic decoration or client rendering. Client-only exclusions and their
startup failures remain recorded in the prepared fixture provenance.

## 지하 지형과 물길

The 2026-11-05 scale-2 native comparison used seed `6187795302574383407`,
Streams 2.16.2, Terralith 2.6.2, Lithostitched, identical model/config inputs and
fresh V11 river caches. In 64 deep-ocean chunks centered at `(-225,253)`, the
lowest sampled physical floor changed from Y=-5 to Y=-204; all 1,024 sampled
columns retained sea-level water and bottom bedrock, with zero lava above the
ocean floor. Saved MCA blocks independently matched the floor/water diagnostic.
Separate coastal chunks exercise V3 physical streams and dry cave evidence.
All 205 planned coastal wet columns had water and supported beds; 32 downstream
current samples, eight native item-push checks and eight marker serialization
checks passed. The final deep-ocean restart preserved physical blocks, water,
material bands, saved profile and its freshly recomputed base-height fingerprint.
See `build/deep-world-v2-review/ocean-comparison.json`, `saved-ocean-checks.json`
and the archived native receipts. These ocean-only runs do not establish native
land-decoration parity or full RPG-modpack compatibility; land height identity
is covered by the exhaustive pure conversion check. Timings are one matched pair,
not evidence of a speedup. Saved-block restart checks and freshly recomputed AI
base-height fingerprints are separate: an earlier coastal restart preserved its
blocks/materials/river checks while its fresh base-height hash differed.

### 지하수 버전별 결과

The **version 1** stream validation on 2026-11-03 used seed `6187795302574383407`,
Streams 2.16.2, Terralith 2.6.2, Lithostitched 1.8.1 and prefetch 8. Every run
generated a fresh 64-chunk square with matched prepared surface-river caches;
the baseline retained Y=-64 and the candidate enabled the full deep geology
and stream profile. These are FULL chunk-census times, excluding startup and
the additional live-chunk physics/serialization audit:

| TD scale | Minimum Y | Baseline | Deep + streams | Increase |
| --- | ---: | ---: | ---: | ---: |
| 2 | -736 | 55.72 s | 63.95 s | 14.77% |
| 6 | -1968 | 51.66 s | 75.23 s | 45.61% |
| 6, reversed-order repeat | -1968 | 51.95 s | 74.99 s | 44.34% |

All six fresh launches had process exit zero and successful fresh receipts.
The deep fixtures contained 1,413 (scale 2) and 4,201 (scale 6) planned wet
columns, all with actual water, solid support and air above. Each deep run
passed 32 downstream-current samples and eight chunk-level marker round-trips,
unmarked/removed-bed checks and native item-push checks. Saved-block diagrams
matched every planned wet column. Pure model tests cover TD scales 1--6 and
multiple seeds; native performance measurements cover these two regions only.
They remain below the requested 2x generation-time cap, but do not measure
cold Streams planning, gameplay FPS or sustained fluid ticks. No depth fallback
was needed in these measurements.

Evidence: `build/underground-rivers-final-{s2,s6,s6-repeat}-comparison.json`,
`build/underground-rivers-final-suite.json`, and saved diagrams under
`build/underground-rivers-final-saved-s{2,6}`. The separately recorded
`underground-rivers-final-s6-deep` restart was a loaded-chunk correctness test,
not a fresh-generation performance sample. These results establish functional
behavior and bounded performance for version 1, not visual realism. Subsequent
in-game screenshots exposed repetitive oversized dry passages and artificial
foundations; the previous visual acceptance is withdrawn. Version 2 requires its
own fresh receipts and actual client screenshots, including narrow passages and
confluences. Saved-block diagrams alone are insufficient visual acceptance.

Version-2 validation on 2026-11-04 used fresh 64-chunk fixtures at scale 2
(`underground-v3-s2-v2-resume`) and scale 6 (`underground-v3-s6-contact-v2`).
Saved-block auditing found all 656 and 391 planned wet columns respectively;
the scale-six stream is one four-neighbor connected component with no missing
columns. Its strict coverage receipt also records 51 cooled lava-contact beds,
32 flow samples, nine marker/gating/item-push checks and the reversible
above-Y=-48 current check. Evidence is in `build/underground-v3-saved-audit-final.json`
and the corresponding fixture diagnostic receipts. An overlapping, unrelated FPS
run invalidated the scale-six timing comparison; do not use
`build/underground-v3-s6-final-comparison.json` as accepted performance evidence.
The replacement `underground-v3-s6-isolated-{v2,base}` pair passed with fresh
receipts and no external Java process detected during either launch. FULL census
times were 124.18 s versus 89.67 s, a 38.48% increase, within the requested 2x
limit. Both used the same copied scale-six Streams cache and fixed 64-chunk area;
this does not measure cold Streams planning or sustained fluid ticks. The
comparison and process monitor are `build/underground-v3-s6-isolated-comparison.json`
and `build/underground-v3-exclusive-suite.json`. The replacement candidate also
passed strict 391/391 wet-column coverage and all current/marker checks.

`tools/geology/visual_probe.py` captures actual clients in private full-modpack
clones. The source save is read only; its generated chunks are excluded when
preparing a fresh fixture. The initial `small-stream` capture under
`build/geology/visual-probe/captures` shows the narrow granite passage with
night vision and shaders disabled. It establishes that case only, not all
confluences or cave intersections. Model diagrams and frozen-client captures do
not establish sustained water physics or gameplay performance.

The first high-discharge `confluence` capture was rejected: it still showed a
rectangular chamber and transverse water shelf. The above 2026-11-04 timings
and captures predate the subsequent section/topology revision and must not be
treated as acceptance of that revision. `UndergroundRiverSectionAudit.java`
exports sampled width/headroom/asymmetry and graph-derived camera locations;
those measurements support inspection but do not certify visual naturalness.

The final asymmetric-bank revision passed on fresh `underground-v4-s2` and
`underground-v4-s6` fixtures (the directory label predates the final revision).
Both generated a fixed 64-chunk area at centers `(-61,24)` and `(-181,72)`.
Strict native receipts and an independent saved-block audit agree on all
612 / 1,031 planned wet columns, each forming one four-neighbor component with
no missing water or markers. Each passed 32 downstream-current samples and
eight marker round-trips, unmarked/removed-bed gates and item-push checks;
scale 2 also contains eight cooled lava-contact beds. All three suite launches
exited zero with fresh successful receipts and no external Java process detected.
The scale-six FULL census comparison was **91.16 s baseline versus 115.16 s
candidate (+26.32%)**, below the 2x limit. This is one matched warm-cache region,
not a cold-planning or gameplay-FPS measurement. Evidence:
`build/underground-v6-{final-suite,final-comparison,saved-audit}.json`.

The actual `captures/v6-confluence/screenshots/fps-probe.png` was reviewed
independently after the same-camera earlier revisions were rejected. It removes
the paired-walkway appearance and shows an asymmetric cave stream, but this
close angle alone does not establish the joining tributary topology. Keep this
distinction when presenting the image. The complementary `v6-overview` actual
client capture shows the joining channels and downstream continuation from a
spectator cutaway. Its blue void and clipped rock faces are viewing artifacts,
not open-air cave geometry. Both final views passed independent review; this
remains bounded visual evidence, not a geological simulation claim.
Private captures now check free space
before copying and re-extract native libraries instead of inheriting DLL folders.

### 기존 지하층과 비교

The pre-river geology validation on 2026-11-03 used seed `6187795302574383407`, Streams 2.16.2,
Terralith 2.6.2, Lithostitched 1.8.1, river profile 10 and prefetch 8. Each run
generated 64 fresh FULL chunks; each pair began with identical copied inputs
and river caches. Repeats used fresh fixtures and reversed baseline/deep launch
order. The generation source fingerprint was
`484e4224f9b4feb4675c6fef7ed68275a9657ff4e7bc7f15a3a55a766b8ec901`.

| TD scale / floor | Baseline census, two runs | Deep census, two runs | Increase |
| --- | --- | --- | --- |
| 2 / -736 | 57.06 s, 53.81 s | 61.90 s, 62.24 s | 8.5%, 15.6% |
| 6 / -1968 | 51.55 s, 51.73 s | 75.13 s, 76.68 s | 45.7%, 48.2% |

Both remain below the 2x budget in these samples. This measures generation in
these regions with prepared river caches, not cold river planning, gameplay FPS
or every modpack. Native samples covered chunk centers (-16,24) at scale two and
(-48,72) at scale six. All eight runs returned process exit zero and successful
fresh receipts. Deep samples contained caves and varied rocks, all 1,024 sampled
columns had bottom bedrock, no obsolete -64 bedrock shelf remained, base-terrain
height fingerprints matched, and the saved biome-source scale matched 2 or 6.

Evidence lives under `build/underground-v2-{caves,repeat}-s*-comparison.json`
and the corresponding suite receipts. Actual saved-block renderings (not game
screenshots) are in `build/geology-saved-v2-s2` and `build/geology-saved-v2-s6`;
their metadata records the inspected coordinates. Pure geology tests covered
all six scales; the nine-profile model atlas covered three seeds at scales
1, 2 and 6. Resource/reference and Terralith classifier checks also passed.

## 청크 생성

### 지형 재생 시간

A matched local scale-1 test (129 candidate owners, four accepted starts,
foundation checks enabled) measured 121.9 s for the recording audit and
62.7 / 63.0 s for two independent fresh replays. Gradle/server launch through
shutdown took 148.7 s versus 88.7 / 88.7 s, excluding fixture preparation and
manifest hashing. All starts, locate/serialization checks and support results
matched. The 56 tiles occupied about 105 MiB; this fixture's replay made zero
ONNX calls versus 440 during recording. This is a structure regression speedup,
not a general world-generation speedup; other fixtures and unhooked paths may
still perform inference. The one-time recording cost must be amortized over
subsequent iterations.

### Verified October 27 findings

### October 28 Streams-only ablation

`build/chunk-profile/no-streams-abba/summary.json` records fresh
FP32/FP16/FP16/FP32 runs with 287 mod JARs, shaders off, scale 1, and the same
installed TD and diagnostic JARs. Only Streams and its required copied-world
markers were excluded as described above. Source inputs, fresh world metadata,
initial outer cache key sets and region order matched. Both phase boundaries had
TD active/queued zero; Streams trace counts remained zero. All four processes and
receipts succeeded and preserved source-world metadata.

| 64 requested FULL chunks | FP32 seconds (two runs) | FP16 seconds (two runs) | Mean elapsed reduction |
| --- | --- | --- | --- |
| Woodland | 22.925, 18.241 | 17.843, 17.854 | 13.3% |
| Distant ocean | 22.402, 24.692 | 18.747, 17.988 | 22.0% |

For the combined 128 requests, mean elapsed fell 44.130 to 36.216 seconds
(17.9% shorter), or 2.901 to 3.534 requested chunks/second (21.9% more). These
are two trials per precision in these regions. Woodland FP32 variation is large;
do not generalize its mean uplift. Model-call counts matched (11 decoder calls
in woodland, 103 in ocean), while decoder means dropped roughly 86–89 to
49–52 ms. The ocean decoder-time saving closely tracks its elapsed reduction;
the larger woodland difference cannot be attributed entirely to eleven calls.

The earlier same-TD-artifact Streams-enabled FP16 ocean phase took 62.520 seconds
and executed 423 decoder calls, versus 17.988–18.747 seconds and 103 calls without
Streams. It is a separate integration run with different warmed river state,
not an interleaved Streams-on/off speedup guarantee. Its decoder-window telemetry
shows only 12 of 423 publications were exact-key recomputations: most extra work
was new coverage, so increasing cache capacity alone cannot remove that cost.
Native trace domains span about 4097 blocks per side. Reducing this wide-area
planning workload requires examining required versus speculative work and the
sampling design; preserve river correctness when changing either.

### Earlier full-pack profile

The shaders-off full-pack run, 288 active JARs and scale 1, completed both phases
with empty initial inference queues. See
`analysis.json` (`build/chunk-profile/fullpack-oct27-shaders-off/analysis.json`)
and the adjacent raw receipt. The 64 woodland requests took 26.12 seconds; the
64 distant ocean requests took 81.56 seconds. Both include neighboring generation
dependencies and are not throughput benchmarks.

The distant phase spent 68.17 host-observed seconds in ONNX calls (decoder
42.07, base 26.10), while Streams sampler stacks repeatedly awaited TD ground
and complete biome tiles. The woodland phase also exposed substantial TD
structure-preflight CPU work: `StructureTerrain.plan` via village reservation
assembly repeatedly invokes native height/density sampling. C2ME thread names
identify the executor, not the responsible mod. Inspect the task stack before
attributing this cost to C2ME or Streams.

The distant phase had 411 tile evictions before shutdown. This is real planning
cache pressure, but neither that count nor the miss count proves pathological
recomputation. Establish matched cache-policy evidence before changing capacity.

## Structure sampling scope comparison

After checkpoint `36bd42e`, `StructurePlacementRuntime.assemble` scopes only
`StructureTerrain.plan` with the existing provider sampling cursor. Native height,
water and material checks still run. The fast path applies to legacy sampling,
including the tested scale-1 fast-ground profile; nonlegacy sampling falls back.

Four fresh full-pack clones ran in baseline/changed/changed/baseline order with
shaders off, scale 1, the same seed, 288 mod JARs, region order, prefetch 8 and
diagnostic JAR. Input manifests differ only in the TD JAR; both phases began with
idle inference queues. The installed JAR matched the checkpoint build exactly.

| Requested region (64 FULL chunks) | Baseline seconds | Changed seconds | Mean elapsed change |
| --- | --- | --- | --- |
| Woodland | 26.51, 25.76 | 23.92, 24.34 | 26.14 to 24.13 s; 7.7% shorter |
| Distant ocean | 78.49, 78.52 | 77.47, 81.32 | 78.51 to 79.39 s; 1.1% longer |

Woodland provider cache-hit lookups fell from a mean 355.62 million to 65.59
million (81.6% fewer), confirming the intended reduction in repeated lookups.
These are two trials per build, not a general throughput guarantee. Startup and
phase boundaries can warm caches differently even with empty queues; differing
ONNX call counts do not establish an inference optimization. The ocean phase
shows no consistent benefit.

See `comparison.json` (`build/chunk-profile/optimization/comparison.json`)
and its four linked run names for raw receipts and counters. The saved woodland
center columns have identical natural-ground elevations in both pairs. Canopy,
vegetation and some material placements vary even between unmodified runs, so
these results do not establish block-for-block world equivalence; see
`saved-column-parity.json` (`build/chunk-profile/optimization/saved-column-parity.json`).

The separate full native density/support run
`structure-binding-verified` (`build/structure-density/structure-binding-verified/world/density-audit.json`)
exited successfully with a fresh successful receipt: four structure starts,
exact bound/unbound plan parity for an 82-piece adapted desert village, 3,343
CARVERS columns, 109 FEATURES support columns, 12 policy round trips and three
native locate checks. This server fixture uses 29 companion mods and is a
correctness check, not another full-pack timing comparison. Its historical
source needed missing mod files restored before it could load; use its effective
input manifest rather than assuming an old fixture directory is still complete.

## Shared structure heights and tensor-window evidence

The next implementation shares policy-independent native height pairs within one
village candidate-cell choice. The native `height-sharing-audit` support probe
preserved exact plans and rejection details across five policy cases. Its small
same-JVM comparison used 16,168 native height calls versus 49,704 without sharing,
with no concurrent inference; this synthetic reduction is not chunk throughput.
Actual preflight counters avoided 342,556 height calls across 39 choices.

The fresh full-pack `td-height-sharing-a` and `td-height-sharing-b` runs took
23.44/24.22 seconds in woodland and 80.43/79.69 seconds in the distant ocean.
Woodland mean 23.83 seconds is 8.8% below the original 26.14-second baseline but
only 1.3% below the sampling-binding version. That small incremental change is
within the observed run spread; ocean shows no improvement. See
`comparison.json` (`build/chunk-profile/optimization-next/comparison.json`).
Both runs enable optional request telemetry; A uses v1, B uses corrected v2 and
adds internal tensor-window counters. These are additional measurement costs.

Only B can identify internal tensor-window repeats. Its decoder stage computed
111 windows in woodland, including 49 previously computed keys; in the ocean it
computed 470, including 63 repeats. All stage histories remained complete with
zero dropped keys. Ocean ONNX execution was 65.63 seconds of 79.69 seconds elapsed,
including 39.74 seconds in decoder calls. The remaining model calls were base
inference; coarse calls were zero in that phase. Outer tile `sameKindRepeat`
showing zero new windows does **not** exclude this internal tensor LRU churn.
Likewise, ground-to-full new windows cannot automatically be called climate work.
Use the stage counters and actual model-run deltas together.

Increasing only the decoder output cache from 100 to 256 MiB then reduced ocean
decoder repeats from 63 in the instrumented 100-MiB run to 12 in both fresh
`td-decoder-cache-256-a/b` runs. Decoder calls fell from 470 to 423/424. Ocean
elapsed times were 76.93/76.56 seconds (mean 76.75), versus the immediately prior
height-sharing mean 80.06 seconds; 4.1% shorter. Woodland was 23.73/23.85 seconds
with unchanged 49 repeats and no additional consistent benefit.

Across all changes, the two-run means versus the original baseline are woodland
26.14 to 23.79 seconds (9.0% shorter), ocean 78.51 to 76.75 seconds (2.2% shorter).
These are descriptive observations on the sampled regions, not a general
modpack throughput guarantee. The decoder cache's retained-output cap increases
by 156 MiB per pipeline; other stage caps stay at 100 MiB, model execution and
generated-value formulas are unchanged. The cap is not a bound on transient
tensor working memory. See
`decoder-comparison.json` (`build/chunk-profile/optimization-next/decoder-comparison.json`)
and the linked per-run receipts. Saved center ground elevations and biomes match;
some grass/rooted-dirt and vegetation placements vary even between repeated runs.

Final native integration `decoder-cache-final` passed with process exit 0 and a
fresh successful receipt: the same four structure starts and native locate
results, exact planning parity for the 82-piece adapted village, 3,343 CARVERS
columns and 109 FEATURES support columns. Release JAR inspection excluded probe
classes/resources. Artifact hashes and validation links are retained in
`validation.json` (`build/chunk-profile/optimization-next/validation.json`).

## Streams cache saturation regression

Full terrain tiles and elevation-only tiles share one completed-tile budget.
Eviction must choose the oldest entry across both maps. Previously, ground
publication counted both maps but evicted only ground entries: a full cache at
512 tiles immediately discarded each newly computed ground tile. Density-column
sampling then recomputed the same tile repeatedly, even with decoder windows
already cached. This is a TD cache defect present before the Streams batch/marine
changes, not a native Streams inference implementation issue.

The failed `streams-integration-audit` receipt demonstrates this condition:
900 seconds without finishing the first requested batch, roughly 997,000 new
misses/evictions, zero retained ground tiles, and only 63 decoder calls taking
3.27 seconds. Treat that run as failure evidence, never as a throughput sample.
`GroundCacheAdmissionTest` reproduces the original failure at saturated 64/512
targets and verifies admission, bounded combined residency, invalidation and full
upgrades after the fix. It runs with `python -B tools/test_terrain_sampling.py`.

The corrected `streams-cache-fix-audit` completed both regions: woodland 64 FULL
chunks in 24.60 s (2.60 requested chunks/s), ocean 64 in 58.22 s (1.10/s).
Woodland had 21 misses and eight evictions, retaining its new ground tile. The
native marine audit compared seven eligible samples with zero mismatches.
Fresh world metadata, all other input files and the diagnostic JAR matched the
failed reproduction; the only changed release entries were `LocalTerrainProvider`
and its new eviction-candidate record. This demonstrates recovery from the
saturation defect, not a general percentage throughput gain. See
`validation-summary.json` (`build/chunk-profile/streams-cache-fix-artifact/validation-summary.json`).

For a stronger measurement boundary, use `--request-telemetry` together with
`--streams-settle-seconds 15`. This requires an empty TD lane and an unchanged,
error-free native build trace with no inflight builds for 15 seconds. Native
RETURN still precedes TD refinement: this is observed quiescence, not a guarantee
against subsequent work. `--phase-timeout 300` bounds a stalled measurement.
Creating or touching `dump-threads.request` inside an active fixture asks its
launcher to collect a thread dump; the request and any attach error are retained.
A dump perturbs the measurement, so exclude such runs from speed comparisons.

`--streams-ground-marine true|false` and `--streams-batch-sampling true|false`
select the two integration paths on the same candidate JAR. The marine shortcut
applies only to scale 1 legacy sampling; larger scales add height noise after
biome classification and must retain the original predicate. Use
`--streams-ground-marine-audit` separately from timing: it performs the original
full predicate too and requires positive sample count with zero mismatches.
Batch capability is restricted to the audited Streams 2.15.2 caching sampler;
native host height calculation remains in place. It is opt-in, disabled by
default: the matched `streams-batch-abba` comparison found only a 0.33% mean
elapsed-time difference (off 59.40 s, on 59.21 s for 64 fresh ocean FULL chunks),
inside the run spread. All four runs used identical prepared input bytes,
initial outer cache keys and fresh target graphs. Only the nine startup graphs
were copied identically to avoid repeatedly rebuilding them. Initial base-model
batch groupings varied, so their call counts are not claimed identical. See
`summary.json` (`build/chunk-profile/streams-batch-abba/summary.json`).

## Independent biome realism review

이 절은 과거 AI 검토 기록을 읽을 때만 참고합니다. 새 작업은 [플레이어 사진 검토](build.md#player-photo-review)를 따릅니다.

### 검토 자료와 여러 프리셋

Both the build and installer enforce the review in Python; an instruction
in Markdown, a successful screenshot capture, or the implementing agent's own
approval is insufficient. Development builds remain available to generate review
worlds. A missing review, major defect, uninspected image, requested extra capture,
stale capture or judgement, or changed evidence blocks release. This local guard detects
omissions and stale evidence; it cannot prevent someone deliberately modifying
the guard or manually copying a JAR outside the installer.

When changed biomes need different generator presets, register the complete set
before either review. Use a schema-1 JSON declaration with
`kind: "biome-preset-review-declaration"`, the candidate's `artifactSha256`,
`sourceFingerprint`, and a `presets` array. Give each member its own `id`,
`reviewTask`, `seed`, `scale`, `requiredBiomes`, and a `preset` object
containing the boolean biome-source flags `natural_biomes` and `terralith`.
The union of the required biomes must cover every changed biome resource.

```sh
python -B tools/biome_review/presets.py register declaration.json
```

Add `"presetReview": {"id": "MEMBER_ID", "declarationSha256": "REGISTERED_SHA256"}`
to each native plan. The command prints the registered path and digest.
Capture and review each member using its own full-modpack fixture as described
below. The validator reads the actual overworld settings from a preserved,
hash-checked copy of the initial fixture's `level.dat`. Once all reviews pass,
assemble them using the registered declaration path printed by the first command.

```sh
python -B tools/biome_review/presets.py assemble REGISTERED.json --member alpine=ALPINE_REVIEW.json --member dry-grove=GROVE_REVIEW.json --output build/biome-review-set.json
```

Use the assembled file as `--biome-review`. The builder and installer recheck
the declaration, each native world, and each independent review against the JAR.

### 이전 캡처 설정

For a scoped before/after comparison, pass `--baseline-bundle BEFORE/bundle.json`
and repeat `--baseline-view SITE:VIEW` when packaging the candidate. The
reviewer receives those original photographs together with the candidate views.
Each reference photograph must match the frozen bundle, native screenshot,
world settings and site coordinates.

Use a fresh full-modpack `tools/chunk_profile/run.py prepare` fixture with
`--td-jar` pointing to a development build and `--world` selecting the reproduction
metadata. Preserve the installed shaders/settings. Do not generate in the player's
save. Create a schema-1 JSON plan with the fixture's exact `seed`, `scale`, current
`sourceFingerprint` (from `tools/build_evidence.py`), and `artifactSha256`.
Give each new task a stable `reviewTask` (for example `wetland-bank-repair`).
Keep it across fixes, follow-up photos, seeds, and rebuilt JARs. Only use a new
ID for a new task. For plans that predate this field, the ID is
`legacy-seed-<seed>`; their existing reviews count. Pass the plan to
`prepare --biome-review-plan PLAN.json` to check the budget before copying inputs.
Include `requiredBiomes`, rectangular `windows` (`id,minX,maxX,minZ,maxZ`),
reported `regressionSites` (`id,x,z`), and `maxSites` large enough for the
planned coverage. For a scoped report, keep the windows large enough to measure
the frozen patches, photograph the controls, and resolve requested details.
Use `explicitSites` for fixed controls and `inspectionRequests` for detail views;
refer to each required ID in a criterion. For example, a bank repair can name
`bank-west`, `bank-gradual-control` and `inspect-bank-west` in one criterion:
three sites, nine scene images. The full physical window is still measured.
For a broad generator change, omit `reviewScope`, include interior and transition
areas and unaffected control biomes, and cover more than one seed in the
validation plan.

Use `inspectionRequests` (`id,x,z,kind`, with `kind` one of `root`, `bank`,
`underwater`, `boundary`) for follow-up views that need a particular relationship.
The capture resolves these against measured columns within 12 blocks and the
declared windows, retaining the requested position, resolved position and observed
endpoints. It still captures all three views and preserves the original regression
positions. If a former tree or bank no longer exists, record that search result
and photograph the requested position; do not invent an object from a historical
site name. The independent reviewer receives these hash-verified observations
alongside the images and decides whether visible relationships remain unverified.
Bank follow-ups frame the measured crest-to-bed profile, including an oblique
underwater detail when applicable. Root follow-ups inspect actual root/log
connections after settlement; a bounded search that cannot reach a trunk is
reported as incomplete evidence, not silently replaced by a nearby healthy tree.

Run the normal chunk profiler with `--biome-review-plan PLAN.json`. Its client
diagnostic scans actual generated columns and captures aerial, side and detail
views of each selected site. In a scoped review the sites come from the frozen
criteria; an unscoped survey also selects interior, boundary, random and, when
present, anomalous sites from the measured world.
If the measured windows already prove the required coverage is impossible, the
client saves `columns.json`, `selection.json` and the failure reasons in the
receipt. It skips site settlement and all photos. That run cannot be packaged.
Water settlement, actual support blocks and measured ground heights matter;
fixed-time screenshots while flying do not establish spatial coverage.
The diagnostic temporarily fixes its copied world to clear noon while scanning
and capturing, records that lighting in the receipt, and restores the fixture's
day/time and weather rules afterwards. Game ticks still advance for settlement;
installed shaders remain active. This avoids late sites becoming sunset-only
evidence during a long capture run.

### 과거 검토 실행기와 기록 형식

Package and independently review the successful native run:

```powershell
python -B tools/biome_review/bundle.py --fixture FIXTURE --output build/biome-bundle-NAME
python -B tools/biome_review/runner.py --bundle build/biome-bundle-NAME/bundle.json --output build/biome-review-NAME
```

The bundle includes measured elevation/material/water maps, column data, camera
positions, source changes and hashed capture/build evidence. The runner invokes
a fresh read-only `codex exec` session per image batch, groups nearby sites with
all their views (at most nine scene images plus the measured overview), and
retains the raw response and process logs. It uses the locally
authenticated Codex CLI; the process must be allowed to initialize its runtime.
Valid negative reviews do not stop later image batches: collect all location
findings in the same run. Process failures, malformed responses or missing image
inspection stop the run and preserve the unreviewed image IDs. Only a complete
review without unresolved major findings or capture requests can pass.
A scoped task freezes its acceptance criteria, comparison sites, baseline and
round limit before capture. Count the first review in the limit: **at most two
rounds total**, or fewer if requested. A revision does not reset this count.
If the user explicitly authorizes one additional round after that budget is
exhausted, record it once for the same task with `tools/biome_review/budget.py
--plan PLAN --prior-review LAST_REVIEW --authorization TEXT`. This pins the
last completed verdict and consumes the next numbered slot under the original
criteria. A new build or repeat use of the command cannot grant another slot.
The historical unscoped ledger allows three rounds; always honor a lower user
limit. All image batches for one bundle share a round. If a reviewer process
fails and leaves an incomplete receipt, repeat the original runner command
with `--resume` once. The runner uses the original bundle
and output directory, keeps completed responses (including negative ones), and
only runs failed or unstarted batches. This uses the original round and does
not require another Minecraft launch. A completed request for more evidence
requires new evidence; it is not a process failure. The capture launcher checks the
remaining budget before starting Minecraft; the runner claims a numbered slot
before starting Codex. At the limit, stop and report what was fixed, remains
unresolved, or lacks evidence. Exhausting the budget never turns a rejection
into a pass. Preserve the local ledger under `build/biome-review-history/`.
The same evidence gets one recorded review under the same reviewer rules, with
at most one technical resume. Changing only tests does not invalidate a capture
or verdict. If the reviewer or its output schema changes, run `runner.py` on
the same bundle with a new output directory. This is a new verdict and consumes
a remaining round; it never resets the task budget. Changes to offline evidence
tools require rebuilding the affected measurements and bundle from the same
capture. Changes to the capture tools or generated terrain require a new capture.
Legacy receipts with a single combined tool hash cannot prove which capture
tools ran; keep them for comparison and make a fresh capture for release.
Address findings or collect the requested
evidence, preserve prior attempts, and create a new bundle. Source changes require
a fresh generation fixture. Follow-up captures without source changes can use
the profiler's restart path and bundle `--restart`; retain the original evidence.
Final acceptance still requires inspecting the actual images, physical evidence
and all independent findings, not just the aggregate `pass` label.

## Local C-drive cache cleanup (2026-11-13)

The requested conservative cleanup removed **5,368,308,387 bytes (5.37 GB)** of
cache files. The measured free-space increase was 5.33 GB; other applications and
filesystem allocation can affect that value independently of logical file sizes.

| Cache | Removed | Method |
| --- | ---: | --- |
| npm download content (`npm-cache/_cacache`) | 4,810,135,870 bytes | npm 11.13.0 `cache clean` with an explicit cache root; `_npx` retained |
| pip HTTP downloads (`pip/Cache/http-v2`) | 524,996,619 bytes | Removed only HTTP responses; locally built wheels retained |
| uv unreachable cache objects | 33,175,898 bytes | `uv cache prune --offline --no-python-downloads --no-config`; no forced/full cache removal |

All three operations exited successfully. Before/after inventories verified the
retained npm `_npx`, pip wheels and Prism download cache; 1,609 tracked file hashes
matched before this documentation update. No Minecraft/build run was needed.
Local plans, commands, output and verification are retained under
`build/cleanup-20261113-c-drive/` (ignored local evidence).

The Recycle Bin was **not emptied**: its 267 metadata entries yielded no proven
duplicate deletion candidates in the bounded audit. Unique/missing-original data,
ROM analysis work, WSL disks, Codex history, heap dumps, player saves, Windows
files and Gradle offline dependencies were retained. PrismLauncher was running,
so its cache was also retained. npm/pip downloads may need to be fetched again.

For future cleanup, resolve actual user-profile paths explicitly: sandboxed
AppData can point to a separate cache. Check cache users in the real host process
list before applying an audited, path-checked cleanup; never stop user programs
or treat a folder named `tmp` as proof that its contents are disposable.
