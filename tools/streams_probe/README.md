# Streams Reflowing 재현 검사

**이전 월드 전용입니다.** 현재 사용하는 [내장 강](../orogeny/README.md)과 [구조물 검사](../../docs/validation.md#fixtures-and-reproductions)에는 이 모드가 필요 없습니다.

| 목적 | 안내 |
| --- | --- |
| 과거 버전 확인 | [Streams 2.x와 측정 기록](profiles.md) · [3 미리보기](#streams-300-pre218) |
| 보관된 월드와 초기 강 데이터 | [저장된 강 재현](#저장된-강-재현) · [검사 격리](#isolation-and-scope) |
| 채널이 청크 경계에서 끊길 때 | [바이옴 태그](BIOME_COMPAT.md) · [폐광 보호 범위](../streams_shield/README.md) |
| 성능과 개별 검사 | [계산 시간](checks.md) · [위치 검색](checks.md#fast-locate-integration-regression) |

명령은 저장소 최상위 폴더에서 실행합니다.

Opt-in dedicated-server diagnostic for Minecraft 1.21.1 / NeoForge 21.1.249 (default),
audited Streams Reflowing 2.x versions through 2.17.3, native 3.0.0-pre218 and the current Terrain Diffusion source tree. Normal
builds do not include the diagnostic Java directory. Do not package a release
with `probe.init.gradle` enabled.

## Streams 3.0.0-pre218

Use a fresh fixture with the exact NeoForge distribution and its bundled
Reflowing Core. Use `prepare.py --streams-version 3.0.0-pre218` for a small
fixture or the normal `prepare_fixture.py --family streams-probe` workflow for
a modpack. Start with no 2.x river markers or graph files. To test the
[optional settings pack](../../compat/streams/README.md), include it in the
source fixture before preparation. Keep a separate control without the pack.

```powershell
python -B tools/streams_probe/run_suite.py NAME --gradle-user-home .gradle --neoforge-version 21.1.264 --expect-river-cache fresh --native-streams-audit --settle-water --center-chunk=0,0 --max-chunks 12
```

Match the loader version to the manifest. Compare `native_streams_survey`
across identical seeds, scales and centers. The 18 transects count inland
crossings at four-block intervals. A meander may cross more than once, and a
narrow channel can fall between samples. The trace follows a connected reach
near the widest sample, not necessarily the full length from source to sea.
Use `native_streams_water` for the actual cross-section after 100 ticks.
If `widthClipped` is true, the observed width is a lower bound.
Do not request a 2.x TD profile or use V14 regression coordinates here.

## 저장된 강 재현

이전 강 검사에서는 진단용 Java 파일, 리소스, 초기화 스크립트와 Python 도구도 고정합니다. 빌드와 설치 시 이 파일들이 바뀌면 기존 결과를 사용할 수 없습니다.

이전 강 설정을 그대로 재현할 때만 [구조물 검사 준비 명령](../../docs/validation.md#fixtures-and-reproductions)에서 `--fresh-orogeny`를 뺍니다.
이 경우 원본과 일치하는 강 모드가 필요합니다.

To match a different installed loader, pass the same `--neoforge-version` to
`prepare.py` and `run_suite.py`; the runner rejects a manifest/version mismatch.
NeoForge 21.1.264 also needs its dependencies populated in the repository Gradle
cache before the offline suite can run.

For isolated Streams material reproductions, copied TD markers belong under
`world/data` and native river graphs under `world/streamsreflowing`, never at
the run-directory root. Verify those locations and hashes before launch. Fresh
chunks with a copied graph test material changes against old routing; they do
not validate a routing fix. Use a separate fixture without that graph for it.
For a full-modpack saved-route diagnosis, prepare the private client fixture with
`--copy-streams-cache`; it copies every source `streamsreflowing` file and records
its hash in the fixture manifest. It is incompatible with `--without-streams`.
The first launch rechecks that copied starting state. A later review restart
uses the post-generation cache frozen in `restart-input-manifest.json`, because
Streams legitimately writes new plates while generating the first lifecycle.
Use `--generation-trace-sites x,z;x,z` (at most eight columns) on the subsequent
fresh run to record ordinary generation-stage profiles, actual writes and native
Streams plans without a biome-review capture plan. Add `--generation-trace-only`
for a material comparison. The fixture must start with empty chunk storage. Its
receipt lists missing noise and surface observations for the selected coordinates
and records whether the game loaded any requested chunks during that run. This
mode skips timing isolation between regions. The selected regions must
generate those columns. Do not treat a copied-cache fixture as routing-fix evidence.
The Streams suite checks this layout before launching any job, under the shared
lock. It verifies declared mod hashes, and unrun fixtures' declared config and
copied-state hashes. Use `--expect-river-cache fresh` for an unrun world without
graphs, or `present` to require saved graphs. New fixtures prepared with
`prepare_fixture.py --family streams-probe` carry the source runtime identity and
the actual copied-cache policy automatically; missing runtime metadata fails before
copying. The first launch checks all copied hashes even when `level.dat` was copied.
An explicit conflicting cache option is rejected. Later generated-world restarts
verify the post-generation state frozen after the first lifecycle and continue
checking mod hashes. For older fixtures,
omitting the option leaves cache state unconstrained. `--preflight-only` runs the
same checks without starting Gradle or Minecraft (some checks use JDK tools).

For coordinate reproductions, `--block-sites=-1713,-1745;-2148,-1722` derives
chunks using floor division, including negative coordinates. If `--chunks` is
also supplied, every block site must lie in those chunks; order is preserved.
`--max-chunks` must cover the resulting unique chunks. A fixed-chunk
`--surface-audit` requires all 256 columns per chunk and a fresh river export.
The first run and restart must use the same chunks and export bounds:

```text
python tools/streams_probe/run_suite.py trial --gradle-user-home .gradle '--block-sites=-1713,-1745;-2148,-1722' --surface-audit --natural-center=-1750,-1750 --natural-radius 512 --preflight-only
python tools/streams_probe/run_suite.py trial --gradle-user-home .gradle '--block-sites=-1713,-1745;-2148,-1722' --surface-audit --natural-center=-1750,-1750 --natural-radius 512
python tools/streams_probe/run_suite.py trial --gradle-user-home .gradle '--block-sites=-1713,-1745;-2148,-1722' --verify-restart --natural-center=-1750,-1750 --natural-radius 512
```

Quote semicolon-separated arguments in PowerShell. `--verify-restart` checks the
prior successful surface evidence before launching one restart. It preserves
before/after snapshots and the prior receipt/log under the run's
`restart-checks/<id>/`, and publishes the comparison with the suite verdict.
Saved graphs, TD `.dat` markers, surface coordinates, actual blocks, heights, water and
saved biomes must match. Only `ecoTemperature`, `ecoMoisture`, `ecoSlope` and
`originalGroundY` are reported as recomputed diagnostics; their differences do
not establish a saved-world change. Other changed or missing fields fail. This
check covers sampled surface columns, not every block in the world. Malformed
receipt checks become failed suite results rather than leaving an active status.

## Isolation and scope

`prepare.py` copies only selected mod jars, configs and model assets from a Prism
instance. It creates a fresh world below `build/streams-probe/`; existing run
directories are refused. It never copies or edits the player's worlds. The
server listens only on `127.0.0.1:25585`, disables structures and mob spawning,
and sets spawn chunk radius to zero through the gated diagnostic subscriber.
Run one GPU test server at a time.

Preparation writes `eula=true` for the Minecraft development server. Use it only
when authorized to run Minecraft under its EULA.

```powershell
python tools/streams_probe/prepare.py --source '<Prism instance>/minecraft' --name minimal-12345
& tools/streams_probe/run.ps1 -Name minimal-12345 -GradleUserHome '<user>/.gradle'
python tools/streams_probe/summarize.py build/streams-probe/minimal-12345
```

Add `--terralith` to preparation to copy the installed Terralith jar and the
required Lithostitched jar (which embeds Apollib), plus the repository's existing
generated compatibility datapack. Add `--c2me` for the installed parallel chunk
generation mod. Use `--dry-floor 1`
in a **separate new run** to remove the dry-biome stream floor as a limiting
factor. That is an experimental control, not a recommended gameplay setting.

For a causal same-terrain control, prepare a separate run with
`--disable-waterways`, then pass the same `-Chunks '60,29;61,29;62,29;60,30'`
to both runs. This bypasses route discovery and compares identical coordinates.
Use `compare.py ENABLED CONTROL --output REPORT.json` to verify all sampled base
heights and natural biomes match before attributing surface-water differences.
`plot_comparison.py` exports a map from measured blocks, not a game screenshot.

`--fixed-biome minecraft:desert` is a **synthetic biome experiment**: it keeps TD's
terrain function but replaces the entire biome source with a fixed desert. It
does not reproduce a naturally selected desert/ocean biome boundary. Interpret
negative results cautiously because outlet biome conditions also change.

`input-manifest.json` records selected jar/model hashes and the seed.
`build.log` contains Gradle output. `logs/latest.log` contains game output.
The probe emits compact `[TD-SR-PROBE]` JSON records and writes receipts to
`world/td-streams-probe.jsonl` on completion.

## Interpretation

The probe searches for Streams-planned channel samples near the spawn, then
generates a bounded set of FULL chunks through normal server generation. It
records planned channels, actual water (including flowing water), surface
biomes, and the generator's base height versus TD's tile-aligned heightfield.
A run with no candidates is **incomplete**, not a compatibility failure. A
successful server exit alone is not proof that Streams carved correctly.
Read route and block-placement evidence together.

For fixed-chunk diagnosis, pass `-PtdProbe.planAudit=true` directly to Gradle
with the probe init script and an **absolute** `-PtdProbeDir` path. After each
requested FULL chunk, this queries the already initialized Streams engine and
writes `td-streams-probe-plan-audit-<x>-<z>.csv` in the world directory. Check
`planAuditStatus` before interpreting it: an absent engine or reflection error
is not a negative route result. `naturalPreCarveY` is the first-air boundary;
`naturalGroundMinusPlanWater` subtracts one before comparing to planned water.
`actualGroundY` is the separate post-generation ground measurement. These are
post-generation plans, not a trace captured during the original carve call.

Total water and water below the base-height boundary include underground water
from other generation stages. The savanna control demonstrated this directly:
the control contained *more total underground water* while having no surface
water. Compare matched **surface** columns, not total water volume, to attribute
a carved surface waterway.

The TD pre-carve value is its density-zero boundary; the expected highest solid
block is one lower. Runtime surface heightmaps and base-height queries have
different conventions. Generated decorations and carving can change actual
surface heights.

The test disables normal spawn pre-generation and structures to isolate terrain
and stream placement. It does not establish compatibility with all mods in the
player's pack, structures, client rendering, or visually natural waterways.

## Verified setup pitfalls

- Streams 2.13.1 requires NeoForge >=21.1.173. The repository default 21.1.80
  cannot load it; `run.ps1` overrides the version to the user's 21.1.249 without
  changing project defaults.
- Pass dotted Gradle properties as single quoted strings/argument-array entries
  in PowerShell. An unquoted `-Pneoforge_version=21.1.249` was received as `21`,
  producing a misleading Minecraft 1.21.11 classpath error.
- Offline compilation may succeed while offline server launch fails because
  server-only runtime dependencies have not been cached. The first run can
  download these; later runs may use `-Offline`.
- NeoForge can exit with a successful Gradle task after a mod-loading failure.
  Require the probe's own completion receipt and actual chunk measurements.
- With spawn radius zero, Streams may not yet have an engine at ServerStarted.
  Route discovery initializes its normal lazy engine factory before querying it.

## 모드와 월드 설정

### Reusing the tested setup in a modpack

Use the tested Terralith surface pack with `terralith=true` and
`natural_biomes=true`, and keep `generateStreams`, `generateLakes`,
`vanillaWaterFlow` and `flowVanillaRivers` enabled. Matching the mod JARs alone
does not match the saved world's biome source, scale or selected datapacks.
The default dedicated-server preset can leave `natural_biomes=false` even when
the client-created world uses ecology biomes. Before terrain or village-density
comparisons, record and assert the seed, runtime scale, `naturalBiomes`,
`terralith`, `showcase` and pinned river profile. Copy the source generator
settings into a chunk-empty fixture when reproducing a saved world.

For a new scale-5 world, enable the pack first, then choose Terrain Diffusion,
Customize, World Scale 5, Done, and Create. Customize sets both the dimension
type and the pending runtime scale. A datapack dimension type alone does not
set the runtime scale: first-load initialization otherwise defaults to 2.
Make Customize the last world-type action before creation.

If generation is disabled while vanilla-river flow remains enabled,
`StreamFlowNet.onChunkSent` can first initialize Streams' calibration on the
server thread and wait for distant TD heightmap tiles. Check this call path,
actual settings and selected world datapacks when diagnosing missing chunks;
keep the requested river features enabled during the comparison.

### 기존 월드 초기화와 생태계

For existing unmarked worlds and older audited Streams versions, Streams still
performs its own cold terrain calibration before origin warmup. Preserve
the same world's `streamsreflowing/minecraft_overworld/fastcal-v10.txt` and native
network store on restart. Do not transplant calibration between seeds or changed
TD model settings: its native header does not fingerprint the TD model/seed.

For the enabled integration audit, prepare from a Streams-enabled instance and
pass these quoted Gradle arguments through `probe.init.gradle`:

```text
-PtdProbe.playerPrefetchAudit=true
-PtdProbe.playerPrefetchMode=enabled
-PtdProbe.streamsTopologyAudit=true
-PtdProbe.topologyCenterX=-1425
-PtdProbe.topologyCenterZ=8
-PtdProbe.topologyRadius=512
```

Those coordinates refer to the Terralith fixture seed `6187795302574383407`.
The topology search is bounded and reports missing source/junction/outlet roles
as a failed audit. It identifies directed native segment endpoints and joins,
then verifies nearby native plans and actual water/bed blocks;
the native tick audit waits for ticking chunks before 100 server ticks. Run the
same probe world again for the immutable successful topology baseline check.
The older disabled-player audit proves only the Streams-disabled preview path.

`prepare-playtest.py --source-instance PRISM_INSTANCE --probe COMPLETED_PROBE
--jar PRODUCTION_JAR --output NEW_DIRECTORY --spawn X Y Z` stages **TD Streams
Integrated 1.21.1**, containing world **TD Streams Rivers**. It requires successful
enabled player, topology and tick receipts, preserves the native world data, and
refuses an existing output or an enabled standalone preview.

Use `--instance-name`, `--world-name`, and repeated `--client-mod PATH.jar` to
stage a separately named repaired instance with Sodium and Xaero's World Map.
Prepare its probe with `--c2me` to carry the same tested C2ME build into play.
For natural existing shores, `allWaterBanks=0` skips the extra bank pass around
non-Streams water; `customBanks=true` retains native Streams' own banks.

For surface regressions, `-PtdProbe.surfaceAudit=true` records actual ground
material, saved biome and direct biome-source output per column. The optional
surface-rule trace records the active resource and decoded runtime rule. In the
same-seed coastal fixture, use chunks `-75,7;-74,7;-75,8;-74,8`. Compare exposed
water (`surfaceY == topWaterY`) separately from water underneath solid ground.
Run causal controls in fresh worlds: a no-Streams control still reproduced the
old small ponds, while a no-carvers control removed them. Do not attribute all
water or sand in a Streams-enabled world to Streams.

Generated instances and screenshots stay under `build/`; installation preserves prior instances.

For natural-biome worlds, add `-PtdProbe.ecologyAudit=true` with `surfaceAudit`.
The per-column CSV appends continuous cover, temperature, moisture and slope,
plus actual log evidence above the original TD ground. Log columns are a trunk
proxy, not a canopy-area measurement. `-PtdProbe.ecologyOverview=true` writes an
8192-by-8192-block coarse-only overview at 64-block spacing to find candidate
ecotones. It uses the saved world scale and assumes zero slope/no coast; validate
selected locations in actual generated chunks before judging the scenery.
Use `ecologyOverviewRadius` and `ecologyOverviewStep` for a wider search; the
diagnostic limits the radius to 32768 blocks and the grid to 512 samples per side.
Tree cover measures woody vegetation, not bare ground. A dirt threshold of 0.58
made the tested temperate grassland mostly coarse dirt; 0.40 restored grass as
the dominant surface. Use biome IDs, climate fields and actual generated block
counts as the primary validation; biome IDs alone do not describe the resulting
soil or vegetation. Screenshots are an optional final appearance check, not a
substitute for reading the generation data or a reason to repeat scene tours.

## 버전별 검사 선택

### Lush Cave Ruins와 실행 환경

For Lush Cave Ruins acceptance, include the installed LCR JAR in a fresh fixture
and record it in the input manifest, then add `--lush-cave-ruins-audit` to the
normal river lifecycle. The audit uses native random-spread locate (at most six
placement-region rings by default; `--center-chunk` also centers this lookup), checks the actual generation anchor biome,
loads every touched chunk to FULL and counts physical mud bricks. It also checks
each piece's center against the local surface and round-trips the structure NBT.
This is not a visual review of every room or a whole-modpack compatibility test.
Failures retain candidate evidence in `world/td-lush-cave-ruins-audit-failed.json`.
The opt-in anchor observer records the accepted `GenerationStub` during native
generation. Do not require its position to lie inside the root piece or replay
generation to infer it: LCR's named bottom jigsaw can produce an eligibility
anchor one block above the root bounding box. The audit also checks the native
spacing/separation and 441 candidate positions for the 1,000-block reference
distance requirement; saved structures from older layouts are not covered.

`run_suite.py` checks the selected patched `neoforge-<version>-merged.jar`
against the production tree-ground selector before launching any Gradle child,
including in `--preflight-only` mode. The exact event-aware method descriptor and
its single `Context.setBlock` invocation must match; missing local artifacts fail
before launch. A real run records `runtime-preflight.json`. This bytecode check
does not replace a lifecycle test with the installed mods and Mixin transforms.

Match the player's terrain scale explicitly with `prepare.py --scale 1` (or the
saved value). The base preset defaults to scale 2: the same seed at a different
scale does not reproduce coastal heights or biomes. Preparation records both a
fresh scale marker and, when necessary, a matching world-preset override. Verify
the saved dimension type and scale marker before comparing screenshot coordinates.

### 2.17 계열

The normal `run_suite.py` entry point automatically runs `audit_2171.py`,
`test_2171_adapter.py`, `test_2171_inference.py`, `test_2171_network.py`,
`test_2171_seagrass.py` and `test_2171_gate.py` for Streams 2.17.1/2.17.3.
It identifies the actual fixture JAR by mod metadata and uses the selected JDK.
A failed check, duplicate JAR or unaudited future version stops before Gradle
launches Minecraft. `--preflight-only` runs these checks without generating a
world; use a valid prepared fixture, not a previously run fixture with extra
runtime-created input directories. Legacy 2.13.1/2.13.5/2.13.8/2.15.2/2.16.2 retain their
existing validation routes and are explicitly reported as `legacy_not_covered`.
The scripts select the exact adapter from the JAR metadata. 2.17.3 has separate
sampler, graph and flora hooks: its wetness interface, watershed persistence
helper and flora feature were renamed. Never enable the 2.17.1 private targets
by widening their gate. The static audit requires all three inference invocation
targets in the actual `engine` method, including the watershed helper.
Prepare a fresh fixture with the matching `--streams-version` and the installed
`streamsreflowing.properties`. Use `--natural-rivers true` for V14, or `false`
for an otherwise identical native baseline. The `streams_profile` receipt must
confirm the requested profile and exact terrain. V14 also requires the observed
engine config to meet watershed 2048 and accumulation 24 minimums. Existing
enabled V1-V13 worlds are unsupported; do not copy their markers or caches.
Fresh V14 checks also require a nonzero completed `natural_network_policy`
counter with no failures. A matching config alone does not prove the graph hook
ran: 2.17.1's normal engine calls the five-argument domain builder; its
six-argument plate-key builder is a different path.

For 2.17.3, automatic preflight also runs `test_2173_bank_material.py`,
`test_2173_bed_hook.py`, `test_2173_raised_cap_policy.py` and
`test_river_regression_contract.py`. The old 2.16.2
bank-material and shallow-bed hooks remain version-gated and cannot protect a
2.17.3 world. The new cap hook covers all twelve exposed-top helper calls plus
the direct recap and vegetation writes; the depth hook follows the renamed
shared helper and its four callers. Keep the exact-version gate tests when
updating Streams, and inspect actual cap/bed blocks after water settlement.
Registry, network and biome checks alone do not cover these visual regressions.
The geometry guard rejects redundant
air caps only above original dry ground already containing the planned water;
it retains channel floors, lower-bank containment and existing solid/fluid blocks.

`--river-regression-audit` is a targeted post-settlement check for the November
15 screenshot seed `7756831701670037456`, scale 1, profile 14. It requires
explicit chunks and `--settle-water`, and checks the desert bank near
`-1009,971` and shallow channel near `-1106,1156` against their native plans.
Use identical initial river-cache inputs for before/after comparisons. Never
repair or regenerate the player's original chunks to run this check.
For climate assertions, sample the generator biome at its first-air height and
the original `NaturalEcology` field. Streams may replace the saved biome with
`minecraft:river`; ecology land IDs are one-based (`BIOMES.indexOf(label) + 1`).
The audit uses `RiverRegressionContract`; automatic preflight tests its real
classifier mapping and the Y71-to-Y72 quart boundary before game startup.
Normal Gradle `runServer` already compiles diagnostic Java before launching the
game; no additional full Gradle build is needed for this check.

For Streams 2.17.3, supply this successful settled-water run as `--validation`
on the first build and after river-relevant changes. The build records a local
reference in `build/river-baselines/` after checking the prepared Streams JAR,
production sources, frozen diagnostic inputs and physical results. Keep the
original evidence, manifest and result file. Missing or changed evidence,
a different Streams JAR or changed river inputs require a new audit.

`tools/river_impact.py` compares production files including uncommitted
additions and deletions. It includes noise, terrain height, drainage, water,
bed and bank material, submerged features, shared writers and unknown inputs.
It excludes reviewed above-water plant rules and presentation changes. Mixed
biome files retain the other features and their generation stages.
For a plant-only update, submit current plant validation as usual and omit
the river run. The installer checks the destination's Streams JAR before
copying. An explicitly submitted failing river check still blocks release.

The 2026-11-15 `river-regression-fixed3` full-pipeline run passed on 12 fresh
chunks after 100 actual ticks with the installed gameplay mods and 85 copied
river graphs. At `-1009,971`, sand ended at Y71 with air at Y72–73, replacing
the raised grass/fern cap; adjacent channel water remained Y71 over solid Y70.
At `-1106,1156`, water Y91 stood over bed Y90, matching the native shallow plan
instead of the reproduced two-water-block pit. These are generated/saved-block
checks, not client shader screenshots or automatic repair of existing saves.

### 물속 재질과 수초

For submerged grass beds, first run `tools/ecology/test_tree_ground.py`.
The full instance reproduced the November 13 screenshot at `1508,80,171`:
Streams writes mud, then vanilla `AlterGroundDecorator.placeBlockAt` replaces it
with grass. Terralith 2.6.2 supplies the grass-producing tree decorators.
The production hook retains submerged ground only during that tree decorator in
natural TD overworlds; it does not rewrite Streams' channel or water placement.
Use `--river-bed-material-audit --settle-water --chunks X,Z;X,Z` on a fresh
fixture containing an above-sea river. The audit reads physical water supports
after 100 actual ticks, requires above-sea water coverage and rejects submerged
grass. Zero material-policy counters mean the sampled generation did not exercise
the repair; a clean bed alone does not prove that a reported grass bed was fixed.
Reduced fixtures missed this interaction despite using the same seed and scale.
The actual 287-mod instance, with copied world settings and native river caches,
retained 26 submerged grass blocks in the saved copy and generated 14 in a fresh
copy over `x1500..1516,z163..179,y75..84`. Both observations followed at least
100 actual server ticks. Generation traces, not block tags, identified the writer.
`instance-client-probe/` provides a strictly gated integrated-client observer for
these copies; it is never packaged into the production mod.
The fixed full-instance fresh copy retained all 48 sampled water supports and
zero submerged grass after 105 server ticks (332 guarded tree-ground writes
across the loaded area). The target bed remained mud, and dry grass decoration
still occurred. This client comparison used the production policy and mixin
sources with package-only relocation in a temporary diagnostic mod, leaving the
installed TD JAR unchanged. The unrelocated production mixin also passed the
separate NeoForge server lifecycle audit. NeoForge's actual ground write is in
the three-argument `placeBlockAt(Context, BlockPos, AlterGroundEvent.StateProvider)`
overload; target its full descriptor rather than the two-argument bridge.

For another same-instance reproduction, explicitly prepare a separate
`TD-River-*` copied save and use `instance-client-probe/run.py --world <copy>
--probe <observer.jar> --output build/<fresh-run>`. The original player save is
never a probe target. Build the observer with `instance-client-probe/build.py
--output-dir build/<fresh-build>`; neither command replaces the installed TD JAR.
The runner checks the actual client runtime and compiled fix annotation before
copying the temporary diagnostic mod or launching the client. The optional
`--tree-ground-fix` build/run mode adds a relocated fix for an old installed
baseline and is rejected if the installed TD already contains that fix.

Without `--baseline <prior-run>`, a run is only `success_observation`. A comparison
can report `verified_regression` only with a reproduced grass baseline, matching
captured inputs and observer, at least 100 server ticks, equal nonzero water
coverage, zero fixed grass and a nonzero repair counter. A clean unrelated sample
or an unexercised hook cannot meet this condition. Preserve the full instance
environment before reducing mods; this choice still requires human judgment.
The dedicated-server material audit checks its sampled bed and alone does not
establish a matched full-instance regression.

Add `--vanilla-kelp-audit` to the same launch for native registered cold/warm kelp
placement on virtual oceans at depths 1, 6, 7 and 12. This is a placement check,
not coastal visual acceptance; it does not require Hybrid Aquatic.
Structure preflight must also propagate the exact plate-readiness signal:
2.17.1 uses `StreamsWorldgen$NoDecompilePermissionEver_002`, while 2.17.3 uses
`StreamsWorldgen$SourceGivenToAuthorizedOnly_002`. The former name is an unrelated
input record in 2.17.3; select test signals by JAR version. Treating
it as an ordinary failure caches an empty unified-village reservation. Run
`tools/structure_placement/run_preflight_tests.py <installed-jar>` and require a
native structure start after the pending plates complete; a successful build
with zero starts does not validate structure adaptation.
`--network-audit --natural-center=X,Z --natural-radius=N` exports bounded native
graph evidence without the legacy surface audit. Graph evidence does not prove
physical river generation; retain generated-chunk receipts as well.

The 2.17.1 `engine(WorldGenLevel)` calls `RiverEngine`'s constructor directly.
An additional private factory has the same constructor call but is not the
world-engine call site; audit the enclosing method as well as the descriptor.
For bounded native discovery, use `--center-chunk X,Z --inland-routes` to avoid
counting marine channels as inland rivers. Restart the discovered fixed `--chunks`
with `--plan-audit --settle-water`, retain both receipts/CSVs and compare native
`.srn` graph hashes and plan fields. Native `.srt` terrain caches can grow during
sampling and are not graph identity evidence. Plan audits require 256 fresh,
15-column rows per chunk, including after a loaded-chunk restart. Physical fields
are reread after optional water settlement; older CSVs used generation-time
snapshots and cannot prove post-tick water presence. `actualGroundY` is the first
non-water block below WORLD_SURFACE and can include leaves, not only river bed.
The older `--verify-restart` route also invokes the legacy graph
export and is not the native-only acceptance path.

`--cold-weather-audit` currently compares global inference counters. Concurrent
native Streams prefetch can produce a false "weather lookup triggered inference"
failure. Run this audit separately on saved, fixed `--chunks`, without route
discovery or `--plan-audit`, so the weather calls can be measured in isolation.
This validates weather behavior separately from concurrent river generation.

### 2.16.2

For 2.16.2, run the static hook audit, `test_2162_adapter.py`,
`test_2162_network.py` and `test_2162_gate.py` before the native suite.
For V11 planform changes also run `python tools/river_planner/test_natural_planform.py`.
V11 bends only eligible long straight runs before native graph indexing/caching;
new 2.16.2 worlds select V11 while saved profiles and older adapters retain V10
or earlier. Use a fresh, uninitialized fixture without a natural-profile marker
to test selection, then verify its persisted V11 marker and repeat the same fixture
to check saved-graph restart. Do not upgrade a player save's marker or reuse a
V10 native graph as evidence of V11 generation. Compare saved surface water;
total water also includes underground rivers.

The 2.16.2 graph contains valid zero-width source records and half-block
segments with quantized grade steps. Preserve those records without rejecting
unrelated runs; evaluate the whole run's slope. Graph grade is above physical
water by `ditchInset`, so V11 bank checks must account for that inset and use
the original TD terrain sampler. Fetch that sampler only inside the V11 gate:
saved profiles before V6 have no terrain binding.

The screenshot-region regression (seed `-1865570798092571362`, X704–783,
Z912–943) reduced the longest constant-width surface-water edge from 52 blocks
on V10/2.16.2 to 10 on V11/2.16.2 (V10/2.15.2: 15). The corrected water remained
one connected component. Native topology and 100-tick checks passed on first
generation and restart; all four saved graph hashes and the sampled surface
grid were unchanged after restart. Evidence is in
`build/straight-river-nov05-analysis/`; this small fresh fixture is not a
whole-modpack gameplay or performance benchmark.

Prepare with `--streams-version 2.16.2`; this requires the current
`streamsreflowing.properties`. The selected FP16 decoder must be copied and
hashed with the other model assets when `decoder_precision=fp16`; missing it
fails during mod construction before the probe can produce a receipt.
Use `run_suite.py NAME --gradle-user-home .gradle --topology-audit
--inference-metrics`, retain the first-run receipt, then repeat the same fixture
for saved-graph restart validation. Never count a successful Gradle exit with
a missing diagnostic receipt as a pass.

### Terrain Slabs와 Landmarks

For Terrain Slabs contour and Landmarks placement checks, run
`python tools/streams_probe/run_suite.py --gradle-user-home .gradle --terrain-slab-audit NAME`
on a fresh V10 fixture prepared with `--terralith --streams-version 2.15.2`.
Include Terrain Slabs 3.1.2 and its Architectury 13 dependency, copy the Terrain
Slabs configuration, and record those additions in the fixture input manifest.
Add Landmarks 1.2.0 to validate all nine loaded rarity filters; a fixture without
Landmarks instead checks that the optional overrides are absent. Include Apotheosis
8.9.0 with Placebo 9.9.4 and Apothic Attributes 2.11.0 to reproduce the reported
deep-ocean/boreal feature-order cycle; copy matching configurations and record the
additional inputs. Without Apotheosis the reduced fixture misses that collision.
The audit requires
exactly one ocean slab alias on `terralith:deep_warm_ocean`, tests an opposed-order
negative control, and sorts the full modified
Overworld and active biome sets. The alias uses constant count 1 to differ by
value from the native placement without changing origin, frequency or RNG state.
It requires one slab pass in each of the ten ocean biomes and reports whether
replacing the alias with the native placement reproduces the deep-ocean/boreal
cycle. Reproduction is mandatory when Apotheosis is loaded.
It invokes native admission and generation against controlled terrain and also
generates chunk (0, -33) to FULL, requiring a fresh successful receipt.
It is not a full-modpack visual test or a real-world frequency census.

## 마을과 지형 검사

Settlement candidates can use a completed Streams network survey for their
world. Generate the survey on a matching fixture with the Streams suite's
`--network-audit --natural-center X,Z --natural-radius 1152` options. The
offline exporter checks the seed and scale against both the level and river
metadata, then preserves the surveyed coverage. For example, to export the
survey for seed 42 at scale 2, run

```sh
python -B tools/streams_probe/export_settlement_plan.py survey/world exported/td-settlement-rivers-v1.csv --expected-seed 42 --expected-scale 2
```

Place the resulting file in the matching world's `data/` directory before
loading it. TD prefers dry ground 24–128 blocks from the planned bank only in
cells whose entire candidate area falls inside the measured coverage. The normal
biome, support, slope, footprint and quota checks still decide viability. With
no survey or partial coverage the seeded candidate order applies.

Streams Reflowing's `StructurePlatesPending` signal must escape speculative preflight so the chunk scheduler can wait for river data and retry.
Caching an empty result instead can suppress later candidates. Check the actual signal and cache retry with the matching JAR.

```text
python tools/structure_placement/run_fast_tests.py --only preflight --streams-jar "path/to/Streams.jar"
```

For an air-height sample, run `python -B tools/geology/verify_noise_ceiling.py WORLD
--noise-settings SETTINGS.json --dimension-type TYPE.json --padding 0` on a native
Streams surface audit. Supply the active registry files for that world's Overworld.
The tool compares its per-chunk bound from vanilla's base-height query with saved
blocks after decoration. A runtime noise-fill cutoff requires separate measurements
at the NOISE stage.

## Natural shore and World Preview color validation

`-PtdProbe.shoreAudit=true` reads exact tile ecology over a bounded 512x256
block coastal area by default, then generates representative low/high shore
chunks for `surfaceAudit`. It is not the coarse ecology overview. Only the
exact Terralith gravel-beach ID counts as gravel; other positive terrain IDs
include oceans and cliffs. Native Streams can replace saved biomes with river,
so compare biome/material pairs and report those overrides separately.

Seed 6187795302574383407 at scale 2: the shore revision checked 15 chunks /
3,840 columns across two runs. Dry sand-shore columns were 81/81 sand and dry
rock-shore columns 18/18 stone. All 68 matching former gravel-beach columns at
the old fixture became the surrounding forest; 66 had grass and 2 dirt.
2,304 matching original TD ground heights were unchanged. Native topology and
100 ticks passed, with the topology baseline matching on restart. This bounded
fixture reached sand and rock; gravel and snowy beach were covered by numeric
selection and surface-resource checks, not by this engine sample.

World Preview 1.3.1's actual `BiomeColorMapReloadListener.parseColorData` accepted
all 14 custom TD color mappings with nonzero RGB. Keep this resource separate
from terrain scheduling: adding map colors does not fix large-range inference
queues or preview seed/scale isolation.

## Ecology showcase and scale constraints

Showcases fix the **land ecology**, not oceans or shores. Returning the selected
land holder before reading terrain hides `IS_OCEAN` from Streams' native outlet
queries. Preserve both Terralith marine alternatives and vanilla ocean fallbacks;
ecological land decoration must likewise skip these marine columns.

The native topology audit proves local source/junction/terminal water and tick
behavior only. Its `outlet` role is a bounded graph endpoint, not proof of a route
to the sea. A marine claim additionally needs direct source-ocean classification
or the original TD marine mask, plus physical water connectivity. The marine receipt records
sparse planned-center checks separately as `sampledCorridorStatus`: dry or unaligned
samples are inconclusive corridor observations, never proof that the whole route is
blocked. The 3D mouth search is capped at 8,192 water nodes and 32,768 checked
positions within 64 blocks of the start horizontally/vertically; it records the exact direct-ocean
water coordinate on success. Separately, `td_marine_mask_connection` records physical sea-level water
whose aligned TD model elevation is negative and whose underlying vanilla biome ID is an ocean. This
keeps the strict direct `IS_OCEAN` result false for legitimate estuary/river source tags. Missing chunks
or a bounded search ending are also inconclusive.

For fixed FULL chunks, pass semicolon-separated chunk coordinates through Gradle,
for example `-PtdProbe.chunks="-90,0;-89,14;-223,42;-223,43"`; the init script forwards
that as `td.streamsProbe.chunks` and bypasses route discovery.

Regenerate scale changes in fresh worlds. The scale codec omits its legacy
default value of 2, so changing that decoding default would reinterpret existing
saves. `tools/ecology/prepare_showcases.py --scale 5` instead writes explicit
scale data and the matching `_scale_5` dimension type into fresh staged copies.
Do not copy old Streams networks or calibration files across scale/biome-source
changes. The template and existing player worlds remain untouched by staging.

In natural ecology, broad climate chooses land labels; local lapse and slope
control continuous vegetation. Per-column cliff labels or local lapse thresholds
can create small biome islands. The broad climate radius is 512 model pixels,
and soil variation uses 64 model-pixel cells with moisture amplitude 0.12.
Run `tools/test_terralith.py` for the pure continuity and resource checks, then
validate new terrain in the engine at the intended scale.

Streams 2.13.1, 2.13.5 and 2.13.8 have audited hook layouts. Native `plateScale` is
already in blocks: scale 5 adapts the installed 768-block setting to 1,920,
width factor 1.0 to 1.3, and maximum half-width 16 to 32. Keep native
headwater width and drainage/merging logic. The compatibility policy applies
only to TD worlds; do not alter the global Streams TOML.

Scale-5 fixture, seed 6187795302574383407, Streams 2.13.5: all eleven land
showcases and the mixed-ecology world passed local topology and 100 ticking
server ticks. In the temperate-forest fixture, saved FULL chunks contained a
1,068-position downhill water path from the confluence (-3699,102,96) to
(-3573,62,699), including 40 one-block cascades across 68 FULL chunks.
The endpoint's original TD model elevation was -1 with vanilla ocean ID 41.
This proves that sampled mainstem reaches TD marine water; it does not prove
every headwater or every native terminal reaches the sea. Sparse center samples
can hit dry bars even when a continuous adjacent water lane exists.
