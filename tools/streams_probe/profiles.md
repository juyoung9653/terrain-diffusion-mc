# Streams 2.x 버전별 동작과 검증 기록

[현재 내장 강](../orogeny/README.md) · [기존 월드 재현](README.md) · [검사 기록](../../docs/history.md)

과거 버전의 저장 방식과 수치를 대조하기 위한 자료입니다. 각 절의 기본값과 설치 설명은 해당 버전을 시험했을 때의 조건입니다.
기존 월드에서는 저장된 강 버전과 모드 구성을 그대로 유지합니다.

| 당시 모드 | 확인할 기록 |
| --- | --- |
| 2.17.1, 2.17.3 | [V14](#v14) |
| 2.16.2 | [V11~V13](#v11-to-v13) |
| 2.15.2, 2.13.8과 이전 | [초기 강 버전과 V10](#초기-강-버전과-v10) · [제방](#narrow-river-overflow-and-active-physics) |
| 3.0.0-pre218 | [별도 미리보기](README.md#streams-300-pre218) |

## V14

Streams **2.17.1 and 2.17.3** use their original engine with TD natural river profile **V14**
in fresh TD worlds. TD supplies exact host terrain, binds asynchronous samplers,
and restores sparse watershed/source selection, connected river hierarchy and
shallow grades after native routing. The effective watershed is pinned before
engine construction and native graph storage is isolated under `td-natural-v14`.
Native carving remains in Streams; legacy private carver and planform hooks are
not enabled. Both native short and tall seagrass writes use TD's existing
seeded placement guard. Existing disabled-profile worlds retain native rivers;
enabled V1-V13 worlds are not migrated to 2.17.1. Use a fresh world for V14.
Terrain Slabs 3.1.2 and Snow Real Magic 12.2.5 keep their separate integrations.

## V11 to V13

New TD worlds with Streams **2.16.2** use natural river profile **V13**.
It retains V11's gentle bends in narrow straight runs of at least 32 blocks, with at most four
blocks of lateral movement. Junctions, source/outlet endpoints and water grades
remain pinned; terrain, lake and watershed-border checks can leave a run unchanged.
Zero-width native source records remain pinned too; they delimit the following
usable run rather than preventing that entire downstream branch from being bent.
Other audited Streams versions still create V10 worlds. Saved V1–V12 worlds retain
their existing geometry and cache namespace, including newly generated chunks.
V11 to V13 worlds require the 2.16.2 adapter and must not be downgraded to older adapters.

V13 limits bank-gap soil repairs to at most two blocks, beside exactly one channel
and an existing dry bank at both the new cap and the level below it. A low riverbed
alone is not lateral support: isolated soil posts and cross-channel soil walls are
not valid bank repairs. Saved V12 worlds retain their previous bank policy.
The same two-block budget includes the optional lip in Streams 2.16.2's native
containment helper. It requires a dry natural footing two blocks thick and an
existing natural bank at crest height. The guard runs before native writes;
it does not remove existing terrain or alter river-network grades.
The optional extra lip is skipped outside channel columns when its containing
crest is already above the planned water. This decision uses the immutable plan,
not neighboring blocks whose state depends on generation order. Channel columns
and water-level containment remain unchanged; the containing crest is retained.
Resolve the lip's target through `engine.plan(x,z)`: the containment helper's
incoming plan can describe the source channel rather than the target bank.
For bank regressions, generate both sides of a chunk boundary and settle water
for 100 ticks (`run_suite.py --settle-water`). A missing neighbor in a saved MCA
snapshot is unavailable evidence, not an air column. `--bank-write-trace=X,Z`
and `--plan-audit` distinguish native containment writes from TD's later repairs.

V12 cannot rely on pre-existing deep cuts: it finds two endpoints on an existing,
unbranched native detour and replaces only its strictly internal reaches with a
direct chord of at most 512 blocks. The native graph is then reassembled and
persisted. A thin roof, lake/border domain, another stream crossing, missing
surface portals or a non-descending outlet rejects the candidate. The chord must
pass the same shared approved masks and direct native-column water checks before
it is published or used at runtime; `ShortRiverTunnelPlanner` remains the shared
roof/portal authority. Streams still owns carving, water, bed and flow, while TD
retains only the roof where that approved native channel passes under the hill.
This is independent of optional deep geology and works with the Y=-64 floor.
One continuous roof must cover the replacement chord, leaving at most 16 blocks
of open approach at each end. Portal gaps and native roof trimming share that
budget; admission checks it again after native water-column fitting. A short
buried patch cannot justify replacing a long surface detour with a straight cut.

The 512-block limit is a TD design choice. It is not a port of
[Tectonic 1.21](https://github.com/Apollounknowndev/tectonic/blob/0d3478e0062941a4f0bd9384f13659f10f88558f/common/src/main/resources/resourcepacks/tectonic/data/tectonic/worldgen/density_function/overworld/underground_river/total.json),
whose density fields determine their own connected lengths. Pure shortcut cases
are covered by `python -B tools/river_planner/test_shortcuts.py` and
`python -B tools/river_planner/test_short_tunnels.py`. Earlier roof-only native
audits accepted a 195.68-block route with just 30.84 blocks of covered centreline.
Those receipts establish roof retention, but do not validate the corrected
shortcut admission: acceptance must also check the exposed length of the entire
replacement chord, not only the enclosed tunnel core.
V12 applies only to new 2.16.2 worlds, leaving V11 and older saved networks untouched.

For native acceptance, run `tools/streams_probe/run_suite.py` with
`--short-tunnel-audit --short-tunnel-center 0,0 --short-tunnel-radius 768`
and the populated `--gradle-user-home .gradle`. FULL generation in one server task
does not advance fluid ticks: shallow descending stream cells can initially be
disconnected. The audit records that state, forces the generated chunks to tick,
then waits 100 actual ticks for native scheduled water updates before requiring
six-face water connectivity, open descending portals, headroom and a solid roof.
It never schedules extra water updates or places water itself. The suite rejects
a `passed` label without the pre-tick record, at least 100 settled ticks, nonempty
physical checks, and matching saved plan/sample hashes. Older receipts without
this evidence are not sufficient for this gate. Its negative cases run with
`python -B -m unittest tools.test_probe_suite`. Preserve the first run's log before
restarting because the suite overwrites `launcher-output.txt`.

### 2.16.2와 2.15.2 지표 보정

Streams 2.15.2 has separate audited bank-material and dry-bank hooks. It keeps
the native ring selection, patterns, biome memo, depth fill and random draws;
TD applies its existing shore and surface policies at the new call sites.
Configuration copies preserve `terrainFit`, `lakeSampleSpacing`, `legacyShaping`
and `adaptiveGridRead`. Exact TD terrain sampling remains tied to the saved
world marker. The 2.13.8 hooks remain available, and unknown versions are not
automatically admitted by these version gates.

Streams **2.16.2** uses a separate, exact-version adapter. It retains TD's saved
exact terrain sampler, scale, natural river profiles 1–10, graph cache namespace,
climate bank materials, recap vegetation and submerged-plant limits. Native record
copies preserve all 44 config components and the new trailing ColumnPlan component.
The old private hooks are not enabled by widening their version gates.
The 2.16.2 exposed-top helper has five direct callers in `place`, in addition
to the bank-material helper and recap write. All three paths need the climate
material correction: a raised cap can otherwise retain grass above the old
world-generation heightmap even after the soil below becomes sand. The binary
audit pins those five calls. Dry vanilla-beach columns over original arid land
also receive sand; checking only the original shore ID misses quart/dithered
biome boundaries. Interior land ecotones keep their existing moisture blending.
Where the existing ecology policy selects sand, the bounded three-layer pass
also accepts Immersive Weathering's `sandy_dirt` and `grassy_sandy_dirt`. Its
raw-generation soil patches can still run in retained vanilla beaches and span
adjacent desert columns, outside the ecology-biome removal list. Both surface
admission and the layer walk must recognise these two soils; gating them only
by the current beach biome leaves the desert side green. Other material choices
retain their existing modded-soil handling.
The local riparian moisture bonus also preserves an originally sandy column when
it would otherwise become grass; already grassy margins and non-grass sediment
choices retain their usual policy.

On 2.16.2, Streams owns bank containment, mouth/lake shaping, raster repair,
per-piece structure shields and scheduling/prefetch. The older TD dry-bank,
pool-grade, lake-level, raster and Better Mineshaft aggregate-shield workarounds
remain restricted to their old releases. Native reflow commands, Flow Wand and
visual effects remain untouched. Old saved chunks are not rewritten; newly
generated banks can differ under the updated native carver. The upstream speed
and CPU claims are not measurements of TD's serialized GPU inference.

Validate this boundary with `tools/streams_probe/audit_streams_compat.py --jar
2.16.2=path/to/Streams.jar --output-dir build/streams-2162-review/audit`,
`tools/streams_probe/test_2162_adapter.py --jar path/to/Streams.jar` and
`tools/streams_probe/test_2162_gate.py`. Also run
`tools/streams_probe/test_2162_network.py --jar path/to/Streams.jar`: segment
getters differ from constructor field names, and the first four no-argument
getters are bounds, not endpoints. Keep the explicit logical accessor map and
forward/reversed endpoint regression when updating this adapter.
Prepare a fresh 2.16.2 fixture using
`tools/streams_probe/prepare.py --streams-version 2.16.2`; it requires the current
`streamsreflowing.properties` rather than silently copying the obsolete TOML.
Run the existing suite with `--gradle-user-home .gradle --topology-audit` and
repeat the same fixture once for the saved-graph restart check. A successful
compile or static hook audit alone does not prove in-world compatibility.

The 2.16.2 integration fixture with Terralith 2.6.2, Lithostitched 1.8.1,
NeoForge 21.1.249 and saved natural profile v10 passed fresh-world and restart
topology checks: source, junction, terminal and flow samples had physical water
and beds after 100 ticks. The restart snapshot matched; all five saved river
graphs, the profile marker and topology snapshot retained their hashes. This
bounded fixture does not establish full-modpack visual coverage or the upstream
CPU reduction claim.

For a 2.15.2 update, run `tools/streams_probe/audit_streams_compat.py --jar
2.15.2=path/to/Streams.jar --output-dir build/streams-audit`, then the startup,
sampler-priority and natural-adapter checks against that JAR. Prepare a fresh
fixture with `tools/streams_probe/prepare.py --streams-version 2.15.2` and use
`tools/streams_probe/run_suite.py NAME --gradle-user-home .gradle --topology-audit`.
The suite requires a fresh passing topology receipt when that option is selected.
Keep cold and restart evidence separately: saved chunks and river graphs make a
restart a different workload. Streams 2.15.2 imports its old common TOML into
`config/streamsreflowing.properties`; the old TOML becomes `.imported`.
Its stall dump distinguishes sampler threads waiting on TD inference from CPU
work. A large sampler pool does not imply parallel GPU inference.
Capture provider counters before shutdown: the river lifecycle reduces the tile
cache from its planning target to the normal target, so final eviction counts
can describe cleanup rather than repeated generation. The probe's `--inference-metrics`
option records ONNX timing and provider counters before cleanup; the suite requires
a metrics receipt when this option is requested. On this Windows/JDK 21 host, JFR
dumps at the non-ASCII workspace path were empty even in a standalone JVM, so use
the built-in timing counters rather than treating an empty recording as evidence.

### 수초와 물 깊이

Streams 2.16.2 can carve a two-block water column where its immutable plan calls
for a one-block bed, leaving small river-floor pockets. The V12+ natural-river
depth hook limits that extra cut before carving, only for non-source,
non-terminal channel columns with matching planned/carver water levels.
Planned deeper beds and native cuts of three or more blocks retain their depth.
This is a carving correction, not a routing/profile migration; existing blocks
and saved river graphs are not rewritten.

Run `tools/vanilla_kelp/test_policy.py`, `tools/river_planner/test_shallow_bed.py`
and `tools/streams_probe/test_2162_bed_hook.py` for focused checks. For the
reported seed/scale/profile fixture, use
`tools/streams_probe/run_water_appearance_suite.py <fresh-fixture-name> --gradle-user-home .gradle --generate-ocean`.
Before any Gradle/Minecraft launch, this entry point runs the receipt-format
regression tests, then checks the depth helper and logical record accessors
against each fixture's actual active Streams 2.16.2 JAR. All selected fixtures
must pass before the first server starts. `--check-only` runs the same preflight
without launching Gradle or Minecraft. These checks do not replace native
generation or the subsequent receipt validation.
It requires native kelp placement/guard evidence and zero isolated one-cell
river-bed dips after 100 actual ticks in forced chunks, with a fresh
physical-column CSV and successful terminal receipt.
`--baseline` records the original dips without accepting them as a fix.
The runner expects new-world river profile 13 by default; use
`--expected-natural-profile 12` explicitly for a prepared historical V12 fixture.
The fixed appearance regression also requires seed `-8990126270512117809` and an
explicit scale-1 `terrain_diffusion_world_settings.dat` input (record its hash as
`freshScaleMarker` in the fixture manifest). A scale-1 biome preset alone does not
set the runtime scale: an unmarked server world defaults to scale 2.
`tools/streams_probe/audit_water_appearance.py` reads saved FULL chunks without
editing them; kelp edge/count statistics are descriptive, not client visual
acceptance. Fixtures may copy the player's river graph to reproduce the routing,
but must start without region/entity/POI files. Streams 2.16.2 plan `source` and
`terminal` flags must use `StreamsRecordAccess`'s audited logical mapping rather
than guessed record accessor names.

The November 6 screenshot reproduction compared 2,304 river columns with the
same copied river graph and 100 ticking updates: isolated bed pockets fell from
7 to 0; all planned columns and water-surface heights matched. Only 27 bed
columns rose one block to their planned bed. The fixed fixture also retained
identical physical columns after save/restart. Native cold/warm kelp checks and
72 saved ocean chunks were verified; no client visual check is implied.

## 초기 강 버전과 V10

These earlier worlds used the separately installed **Streams Reflowing** mod for its
river generation and flowing-water behavior. This repository supplies biome
compatibility, a structure shield, and a versioned NeoForge integration that defers
speculative watershed prefetch on TD terrain. Streams retains its native river
routing, confluences, outlets, vegetation and water flow. New NeoForge TD worlds
with audited Streams 2.13.1/2.13.5/2.13.8 use a persisted **natural river profile v10**:
fine tributaries feed larger drainage-scaled rivers across a larger routing area,
while short independent coastal systems and unprotected short source twigs are
reduced. V4 additionally admits long tributaries with source spacing, preserves
complete protected headwater paths, and extends the narrow part of the width
progression. V6 fits narrow tributary elevations closer to the original terrain
before caching the connected graph, and retains existing bank soil instead of
building raised dirt crests. Grade transitions remain downstream-compatible;
wide channels, lake connections and plate boundaries constrain the correction.
V7 keeps background widening slow and concentrates gradual width growth after
tributary joins, weighted by their native width contribution. Water-adjacent mud
remains; distant native mud painting leaves the existing soil instead. This is
a visual width heuristic, not a discharge simulation. Native currents remain enabled.
V8 raises native source accumulation from a minimum of 6 to 24 before routing;
other V7 configuration remains unchanged. This reduces weak channels without
removing protected cross-plate connections. Existing V1–V7 worlds retain their
saved profiles, including their original source density and cache namespaces.
For narrow TD rivers, set `spillOverWater = false` in Streams' common config;
keep `vanillaWaterFlow` and `flowVanillaRivers` enabled. This restores vanilla
water spreading while retaining downstream currents. Already flooded saved
water can remain supported and needs separate repair in a world copy.
Terrain-confined bends, shallower asymmetric beds and restrained bars
remain. A TD-owned module conservatively smooths
gentle grades before Streams caches the graph. Existing worlds retain their
previous profile; installing the JAR does not rewrite saved rivers. See the
[Streams integration setup and validation](../../tools/streams_probe/README.md).
The Streams mod is installed separately.

V9 keeps V8 routing, narrows dry sediment aprons according to planned channel
width, and checks nearby lakes per column instead of vetoing an entire chunk.
Bank eligibility uses planned water rather than whichever neighboring chunks have
finished carving. With Streams 2.13.8 and Terrain Slabs 3.1.2, a guarded feature
hook prevents automatic slabs from replacing river water or its containing banks.
Generated waterlogged bottom slabs can look like dry, gridded riverbeds; inspect
block states before diagnosing missing water. Older saved profiles and existing
blocks are preserved; installing this JAR does not repair already generated strips.
Low lake rims receive a bounded, world-coordinate taper outside native wetting:
at most two soil blocks are cut, without lowering the containing bank below local
planned water. Run this lake-only finishing even when the native carver returns
false: a dry chunk can own the shore beside a lake in its neighbor. Skipping that
case reproduced a straight cut at a 16-block boundary. Only generated dry bottom
slabs may be cleared as cover; structure protection and higher cliffs are retained.

V10 retains V9 river routing and channel water levels. Streams 2.13.8's direct grass
recap and TD containment caps use the original land climate, not a river biome
overlay. Dry river-biome fringe cells and arid gravel shores also receive the
appropriate mineral surface. A cave can remove support beneath the original soil:
skipping falling-sand placement then leaves a green desert roof. V10 stabilizes
only the lowest existing soil layer with rock, leaving the cavity untouched.
Check generation-stage write traces for these failures; the final biome name
alone cannot identify which mod last wrote a surface. Existing V9 worlds stay V9.
On audited Terrain Slabs 3.1.2, native generated dry grass/dirt slabs on arid
mineral surfaces inherit sand or gravel. Unsupported caps use non-falling rock
slabs, preserving their half and fluid properties; manual, wet and cave slabs are
excluded. Validate final block states as well as bank code: native slab decoration
can change a surface height after its material changes.

On Streams 2.13.8, V10 also resolves nested natural lake masks to the lowest
waterline in their containment group when assembling both fresh and cached graphs.
One saved lake had a 1,543-cell mask at Y106 entirely inside a 1,764-cell mask at
Y107, producing raised source-water shelves around its edge. Masks, dry islands
and list order are preserved; separate, partially overlapping, differently gridded
and excavated lakes are excluded. V9 and older profiles retain their lake levels.
The slab guard now permits native waterlogged ocean slabs in V10 while retaining
the plan-defined river-mouth and bank exclusions and inland-water protection.
Generated bottom slabs in V10 require a connected terrain step, so decorations
and isolated one-block sand bumps/pits do not seed scattered slab patches.
Submerged tall ocean steps can receive waterlogged slabs in source water at the exposed seabed;
dry cliffs, inland water and covered underwater caves retain their exclusions.

New TD Overworlds on Streams 2.13.8 select its native exact host-height sampler
without running its two generic terrain calibration passes. Those passes can
otherwise trigger hundreds of remote AI terrain tiles before the first chunk.
The world-local `data/terrain_diffusion_streams_exact_v1.txt` marker preserves
the choice on restart. Existing unmarked worlds keep their original sampler;
do not delete or transplant the marker. New river layouts may differ from the
previous approximate sampler, while TD's terrain and ecology rules stay unchanged.
Demanded terrain and river-network generation still take time.

The scale-1 same-seed four-chunk regression completed in 72.4 seconds versus
598.7 seconds before this change, with 77 versus 442 requested terrain tiles.
All 1,024 sampled original ground heights and ecology biome IDs matched.
These are isolated server-probe timings, not full modpack client-entry timings.
See the Streams probe guide for startup, persistence and river validation.

V7 wide river banks no longer add a dry block above the neighboring water for
containment. Protected dry soil on the outer slope can be lowered by at most two
blocks, retaining solid soil at the highest nearby planned water Y. Soil over
natural overworld stone is valid support; air, water and non-soil excavation are
still rejected. Steeper reaches retain additional bank relief. The
apron and material transition grow with river width and use coherent variation;
source, junction, structure and non-soil guards remain. Saved bank blocks are not
rewritten. Earlier river profiles retain their previous bank geometry.

On the audited Streams 2.13.1 renderer, natural-world point bars use a coherent
96-block sand/gravel field before both top and depth-fill writes. Original TD
gravel and stone shores override point-bar sand with their own substrate, even
after Streams changes the saved biome to river. This changes sediment material,
not channel geometry or water flow. Rocky Mountains' direct snow decoration is
selected only below freezing; warm steep terrain uses Granite Cliffs instead.

### V10 저장 규칙

New real NeoForge TD Overworlds with audited Streams 2.13.1/2.13.5/2.13.8 pin natural
profile v10 in `data/terrain_diffusion_natural_rivers.dat`. Legacy worlds, Fabric,
worlds without an audited adapter and finite-preview worlds remain disabled.
`-Dtd.rivers.natural=false` opts out **only before the first world creation**;
the saved choice wins on restart. Missing/corrupt profile data beside an existing
natural cache, or loading an enabled world without its audited adapter, stops
generation. Keep the complete world together when copying it. Existing v9 worlds
stay v9; rolling a v10 world back to a v9-only mod requires restoring its matching
pre-v10 world backup, not just swapping the JAR.
For screenshot regressions, assert the resolved biome-source flags and saved scale
before comparing blocks: the bare dedicated-server TD preset uses legacy biomes.
Matching only seed and native Streams graphs reproduced `minecraft:grove` where
the user's compatibility-preset world used ecology steppe. Copy the biome-source
compound and dimension key into a separate, chunk-empty diagnostic world; never
change those fields in the player's save. Compare identical cached native graphs
when isolating bank finishing from graph generation.
Do not recursively exclude `td-*` while copying a playtest world: that also
removes `streamsreflowing/minecraft_overworld/td-natural-vN`, forcing native
graph regeneration and delaying client flow-grid delivery. Preserve profile
data, SRN graphs and raw flow tiles; compare their hashes after staging.
The first marker is written and read back atomically before publishing it to
generation threads: C2ME defers `DimensionDataStorage.save()`, so calling that
method and immediately reading the file is not a synchronous persistence gate.

The implementation is a TD module plus versioned Mixin adapters; it does not
patch, redistribute or require a fork of Streams. Native routing, lake/sea
connections, indexing, water flow and bank decoration remain in Streams.
`NaturalRiverProfile`, `NaturalRiverWatersheds` and `NaturalRiverMorphology` own the independent policy;
`StreamsNaturalConfig`, `StreamsNaturalNetwork` and `StreamsRecordAccess` isolate
the native types. The shipped JARs strip the Java Record attribute: use audited
accessor/constructor layouts, never reflection field order or `isRecord()` alone.

### V5~V7의 수위와 강폭

The v7 trials used **profile v7**. Profiles 1–5 retain their saved configuration and
cache namespaces. V4 adds a deterministic directed-graph selection after the V3
watershed policy: optional tributaries need 0.15 plate scales of remaining path
and 0.05 plate scales of source clearance from retained channels (768 and 256
blocks at scale 5). These are admission criteria, not minimum walking distances:
confluences, meanders, independent mainstems, and protected lake/border/cyclic
connections can remain closer. Each component first retains its longest native
source-to-terminal shortest route; a shorter protected path must not replace
that mainstem. Other mandatory upstream paths are completed before
optional admission so their geometry participates in spacing. A monotone width
response narrows intermediate channels while retaining the source taper and
full widths of 24 blocks or more. Actual wetted width still needs engine checks.

V5 preserves the v4 routing, widths, water grades, lake blending and connectivity
repairs. It adds a bounded dry-bank finishing pass before corner/containment
repairs: only narrow inland corridors may lose up to three soil blocks of bank
height. A one-block freeboard above nearby planned channel water is retained;
gentle reaches get a softer bank ramp than steep reaches. Lakes, sources,
outlets, protected structures/biomes, fluids and non-soil obstructions are
excluded. Exposed material varies in coherent patches rather than per-block
random speckles. The pass runs only while generating new v5 chunks; it does not
reshape a player's saved v4 terrain. V5 uses its own `td-natural-v5` namespace.
For a bounded regression run, `-PtdProbe.naturalBankShapeAudit=true` reports
edited columns and removed blocks; `-PtdRiver.bankTrace=true` emits exact
before/after bank heights for checking cut limits against saved blocks. These
counters alone do not prove water containment or aesthetic quality.

V5's dry-bank trimming did not resolve deeply incised narrow rivers: saved
samples included water 8–11 blocks below physical ground only four blocks to
either side, while its inherited containment pass could build soil crests.
V6 instead raises eligible graph-node grades toward the uncarved TD surface.
It queries the generator's base height directly, bypassing native grade
filtering/calibration. The target water is one block below the original top
solid block, bounded by nearby terrain, a 12-block maximum lift, and a width
fade to zero at half-width four. A graph-wide difference-constraint solver
limits additional descent to half a block per horizontal block and prevents
new downstream ascents; existing sharp falls may flatten without that limit. Final grades are floored to 1/64-block policy precision.
Wide nodes, terminals and sampled lake/border-intersecting reaches pin the
correction. These constraints mean not every stream can achieve the shallow
target. Native indexing is rebuilt before writing the separate v6 cache.

V6 disables TD soil-crest construction beside narrow tributaries and V5 dry-bank trimming, retains
corner connectivity repairs, and suppresses only an audited native dry-bank
AIR write where existing soil should remain. This adds no soil or water. The
hook is ordinal six in `RiverCarverFeature.place` (bytecode 6982 in 2.13.1,
7198 in 2.13.5); the smoke test pins both layouts. Its retained-write counter
does not prove bank containment: later native cleanup and water ticks still
require physical validation. Compare actual saved water and uncarved base
heights as well as images; a passed no-flood audit alone is not naturalness.

V7 inherits the shallow-grade and retained-soil behavior. Before shallow-grade
refinement it changes only native segment widths: slow background growth,
area-proxy contributions at joins, and a carried gradual widening target.
Comparable native tributaries can recover the native main-river scale; tiny
contributions have a weaker effect. Half-width growth limits are 0.001/block
between joins and 0.02/block toward an outstanding join target. These are visual
heuristics using squared native width, not measured discharge. Protected
lake/border edges and outlets keep native widths, with a 128-block approach;
native endpoint differences can remain there. Cyclic components stay native.
Display clamps have small segment-subdivision sensitivity.

V7 also suppresses native MUD skin/depth painting when no actual water exists
within horizontal radius two and vertical distance two of the scanned surface.
The original substrate remains, including any independently generated mud.
The audited helper takes x, z, scanTop: v7 reads its positioned MutableBlockPos;
legacy profiles 1?6 intentionally keep the old argument capture and behavior.
All water-tag fluids count; this test is independent of planned river distance.

For actual current checks, `-PtdProbe.itemFlowAudit=true` warms fixed loaded wet
cells for 100 ticks, then measures ordinary dropped items for 100 server ticks.
`-PtdProbe.itemFlowCells=x,y,z;x,y,z` selects exactly two predetermined samples.
Zero flow or unavailable water is not a pass. The JSON report includes both
initial/warmed vectors, downstream displacement and final water contact.
This tests server physics, not the visible client water texture.
Use the separate `client-flow.init.gradle` with `-PtdClientFlowProbe=true`
for client grid/flow logging every 100 ticks near the player. It includes only
`client-java`, never the automatic server probe. As with the server probe,
do not package a production JAR with this init script enabled.

Fresh v7 validation at scale 5 / seed `6187795302574383407` passed seven
bank boxes and 200 settled ticks with no newly inundated grass. Both freshly
derived source-to-marine routes have face-connected nonascending saved water
(1,155/1,155 required chunks FULL). All 22 fixed narrow samples remain wet;
median surrounding ground above water at offsets 4/8/12 remains 2/2/4 blocks.
In the same seven boxes, exposed mud beyond the water-distance bound changed
from 16 in v6 to zero in v7; 22 water-adjacent exposed and 89 submerged mud
blocks remain. Saved blocks cannot distinguish native skin from terrain mud.
Two predetermined wet cells passed 100-tick item drift after 100 warmup ticks.
Restarting with the opt-out flag retained profile 7 and all four SRN files
byte-for-byte. Evidence is under `build/river-v7-validation` and
`build/river-v7-analysis`.
The Sodium client also received 1,536-byte native flow grids and nonzero
`FluidState.getFlow` at the fixed creek and junction after native initialization.
Initial no-grid/zero-flow readings can persist during that warmup; enabled
config alone does not prove immediate client readiness.

## Narrow-river overflow and active physics

Streams 2.13.5's `spillOverWater = true` overrides `FlowingFluid.isWaterHole`
above source-water pools once its physics grid is available. On narrow TD
cascades this can spread an upper sheet of flowing water onto dry banks.
Use `spillOverWater = false` in `config/streamsreflowing-common.toml` while
retaining `vanillaWaterFlow = true` and `flowVanillaRivers = true`: entity
currents are controlled separately. This is a runtime setting, not a new
terrain profile or a reason to deepen saved rivers.

The earlier 200-tick bank checks did not explicitly activate native physics
grids and cannot establish containment under player-loaded conditions.
Use `-PtdProbe.warmFlowGrids=true` with a predetermined wet channel column
(`flowGridFixedX` / `flowGridFixedZ`) and `-PtdProbe.containmentTicks=1200`.
The probe requires an actual native physics angle there before ticking water.
At the reported v7 location, identical pre-overflow copies produced 245 newly
wet grass cells with spill enabled and zero with it disabled over 1,200 ticks.
Three pre-existing flowing cells outside the native corridor remain separately
reported; the strict all-water containment check does not call these a pass.

Changing the setting alone does not retract an already-supported saved fan.
On an isolated world copy only, `-PtdProbe.resetFlowingWater=true` clears ordinary
non-source water inside the explicit containment bounds, asserts source count
is unchanged, and lets ordinary scheduled fluid ticks refill it. It does not
remove waterlogged blocks or alter soil. Preserve the original save and verify
the repaired copy's source positions, terrain, settled water and item currents
before using it. This flag is diagnostic-only and is absent from release JARs.

The saved-location repair retained all 266 ordinary source-water coordinates;
the bounded 97×97×81 block comparison found 559 changes, all air/water only.
Flowing cells beyond the native half-width plus one block fell from 236 to zero.
Two wet-grass fringe cells remain inside that tolerance, so the stricter
all-wet-grass diagnostic still reports failure. All 262 assessed local native
segments retained a nonascending face-connected water path; this is not a
global outlet proof. Both fixed item samples moved downstream (3.51 / 3.36
blocks) but ended on banks, failing the item audit's final-water-contact gate.
Client play at the original position received a native 1,536-byte flow grid
and nonzero current; after saving, all 310 settled water cells matched the
server result and none of the original 236 escaped cells were wet again.

That repair covered only its explicit bounds, not the whole saved world. A later
report at `(-4504,171,23)` was outside those bounds. Both manually removed source
cells match the native planned pool height (Y171); stale flowing water at Y172
was the spreading sheet. Recomputing only flowing water preserved both sources
and removed the distant spread. Fresh generation of the same 36-chunk cohort
with spill disabled passed 1,200 active-physics ticks with no new wet grass.
Do not infer incorrect source placement solely because replacing a source with
a block changes the resulting flow.

For a complete saved-world pass, `inventory_saved_water.py --world <copy>
--output-dir <inventory>` inventories ordinary non-source water above sea level
in every saved FULL chunk, using packed section palettes. It writes exact target
positions, a one-chunk load halo, hashes and an explicit missing-FULL halo count.
Require that count to be zero before loading the cohort. The default sea level
is 63; pass `--sea-level` if the world uses another value. Empty region files are
allowed; malformed chunk storage fails rather than being treated as dry ground.

Run the dedicated probe on the copy with `-PtdProbe.expectedNaturalProfile=7`,
`-PtdProbe.savedWaterPositions=<inventory>/flow-candidate-positions.txt` and
`-PtdProbe.savedWaterChunks=<inventory>/flow-candidate-halo1-chunks.txt`.
`SavedWaterSettlement` validates the complete target list before mutation,
freezes fluid ticks while clearing it, uses normal server block updates (including
lighting and heightmaps), and schedules ordinary reflow from preserved sources.
It then runs 1,200 ticks and checks that no source positions disappeared.
Its `settled` receipt means the operation completed, not that every water cell
in the world passed a containment test. Validate reported locations and fresh
generation separately. Preserve the user's player/entity data when installing
a tested terrain copy; do not copy diagnostic server level settings over it.

The complete v7 saved-world pass inventoried 7,578 FULL chunks and reset 4,036
ordinary flowing-water cells in 307 chunks, with all 1,137 halo chunks ticking.
After 1,200 ticks, none of the 26,756 captured source positions disappeared;
normal fluid physics added seven sources. This is source-preservation evidence,
not a global containment guarantee. Client inspection at the latest saved
position and the earlier reported bend showed the spreading sheets cleared;
the latest position received a 1,536-byte native grid and nonzero current.
The two reported client regions retained exactly the settled water states after
saving (85 intersecting chunks). The whole-world block diff is not air/water-only:
normal loaded-chunk updates also change leaf distance properties, trigger loose
gravel and plants, and turn 64 ordinary source blocks into bubble columns.
Do not describe this broader operation as preserving every solid block state.
The delivered copy restricts replacement to the 1,137 verified halo chunks,
copying complete settled chunk records (including lighting and heightmaps) into
original region files. Other chunk records and original entity/player data are
preserved. This excludes unrelated falling-gravel updates outside the cohort.

### 제방 재질과 수위 비교

Streams 2.13.8 uses a separate `StreamsBankMaterial2138Mixin`: its bank helper
adds engine and geometry arguments. The plugin selects exactly one bank-material
hook for 2.13.1/2.13.5 or 2.13.8 and rejects other adapter versions. V7 reads the
mutable surface; legacy profiles retain their original x/scan-top mapping.
The extra 2.13.8 pool-grade call is `berm lake level-out`, with a proposal of
`max(current, lakeLevel)`. `StreamsRiverRaster.poolGrade` passes that native raise
through its first guard; it must not be treated as a lowering junction-pool call.
The dry-bank AIR write remains ordinal 6 (bytecode 7843); water stays ordinal 7.
`test_natural_adapter.py` runs `audit_streams_compat.py` for both 2.13.5 and 2.13.8,
pinning descriptors, local positions, write ordinals and the extra call's operands.
Supporting another native version requires another audit, not a blanket gate bypass.

The paired v7 36-chunk carve test uses identical saved native graphs for 2.13.5
and 2.13.8. After 1,200 active physics ticks, all 221 water positions and levels
match exactly and neither exceeds the native width plus one block. The 2.13.8
strict wet-grass gate still reports one cell at `(-4518,177,12)`: its ground is
grass instead of 2.13.5's mud, while the water above it is unchanged. Record that
failure rather than presenting this as a universal containment pass. The settled
saved-v7 fixture on 2.13.8 has zero added/removed water and zero newly wet grass
after a further 1,200 ticks.
An additional cache-free 2.13.8 run exercised native network construction and
v7 confluence refinement, then generated the same 36-chunk cohort. It also had
zero flow beyond width plus one and one strict wet-grass fringe (this time
`(-4492,165,43)`); do not claim the stricter gate passed. Actual 2.13.8 client
play received a 1,536-byte grid and nonzero current. After visiting and saving
both reported locations, the 85-chunk bounded comparison found no water-state
changes. The production NeoForge build excludes the diagnostic package; the
tested copied save is installed separately from the v7 baseline and RPG pack.

The fresh v6 scale-5 validation (seed `6187795302574383407`) generated
1,354 FULL chunks and settled 100 ticks; all seven corridor bank boxes and a
200-tick containment audit passed without newly inundated grass. Both freshly
selected source-to-marine routes have strictly nonascending, face-connected
saved water (1,155/1,155 required chunks FULL). At the fixed 22 v5 narrow
samples, all 22 still contain water. Median ground height above water at
4/8/12 blocks to either side changed from 3/4/6 to 2/2/4 blocks. At
`(-3932,-1433)`, actual water rose from Y216 to Y225 against an original top
solid of Y227. These are sampled results, not a universal shallow-depth bound.
Restarting with `tdRiver.natural=false` retained profile 6 and all four SRN
files byte-for-byte, with topology and settled-water checks passing again.
The retention hook recorded zero writes in this cohort, so the cohort does not
prove its active path; its placement is separately bytecode-audited.

Do not infer grade-only invariants from two separately generated native caches:
C1 and C2 already received different segment counts before shallow refinement.
The upstream reproducibility cause is unresolved. A same-input replay over
6,836 real edges verified preserved XY/width/speed, no lowering or new uphill
edges, a maximum lift of 12, and 6,070 unchanged wide endpoints. Native
reassembly retains the supplied lake list; cross-world lake identity is not a
passing claim. Validate saved routes against each candidate's own graph.

Read current bank tops from `MOTION_BLOCKING_NO_LEAVES`, not `OCEAN_FLOOR_WG`:
after CARVERS, `ProtoChunk.setBlockState` maintains the final heightmaps only.
The stale worldgen map can point at already-carved air and silently skip most
bank edits; it may also be unprimed at the native cut site. V6 retention
checks the existing dry block directly without a heightmap query. Validate on fresh chunks and require actual edit traces. Serialize
ordinary builds and live probe runs: an ordinary compile can remove diagnostic
classes from the shared output while a running probe still needs them.
For a new-world test, `-PtdProbe.expectedNaturalProfile=7` rejects a disabled or
wrong saved profile before exporting plans or requesting chunks. A chunk-empty
copy still needs `Data.initialized=0`; removing caches alone does not make an
initialized legacy world eligible for first-world enablement. Use
`prepare-natural-comparison.py` rather than copying `level.dat` unchanged.

V5 scale-5 validation (seed 6187795302574383407, Streams 2.13.5): a genuinely
new enabled world passed the 1,354-FULL-chunk/100-tick native topology audit,
a 200-tick containment check with zero newly inundated grass, and seven inland
bank boxes with zero outside-channel wet grass. The finishing trace recorded
1,626 lowered columns (1,510 one-block and 116 two-block cuts). Saved FULL
chunks verified 1,508 of those tops; 118 unfinished halo columns were excluded.
Fresh exported graph routes in bounds `-4300,-1700,-2450,750` yielded actual
nonascending, face-connected water paths of 3,511 and 2,032 positions to
sea-level endpoints; all 1,155 requested route chunks were FULL. This is
sampled route/containment evidence, not an all-world guarantee.
Restarting that world with `-PtdRiver.natural=false` retained its enabled v5
marker and all four native graph files byte-for-byte; native topology matched,
and loading saved terrain produced no further bank edits.

### V4

At voxel resolution, v4 raises positive sub-voxel plan half-widths to 0.71
(just over half a block diagonal), including the native source taper. Otherwise
an otherwise continuous spring can rasterize as disconnected puddles. This changes
column plans, not saved native graph geometry. The common plan factory covers
`plan`, `planLean`, alternate plans and their caches. Keep the explicit 22-field
`ColumnPlan` constructor audit; 2.13.1 has a four-argument factory and 2.13.5 adds
the ready-plate array.

Native water-surface inset depends on width. A narrowing reach can therefore
rise one block even along a flat/downhill graph grade. V4 uses the full configured
inset consistently inside the planner's **lake-aware inset method**, keeping its
native lake-level blending. Do not replace global `RiverEngine.insetFor`: the
native graph tracer uses it too. Do not subtract an inferred inset from an already
lake-adjusted column. Regression checks must include both width-transition shelves,
a lake-fed source, an inland lake terminal and a marine mouth.

Near a lake, the incised stream reference can sit below lake backwater. V4 raises
only nonchannel bank references to the nearby lake level when the difference is
within the configured inset; channel water retains the native lake blending.
Audit gross added wet-grass positions against the native lake bitmap, smooth
shore coverage and saved water. A net decrease can conceal new shore leaks.
The native `lakeNear` radius is measured in grid cells, not blocks.

Native lateral junction pooling can lower the upstream side of a tight meander
toward a nearby downstream bend across a dry neck, leaving an uphill obstruction.
V4 accepts that lowering only across a face-connected channel crossing; rounded
diagonal samples need an orthogonal wet-plan bridge. Sources, outlets and nearby
lakes retain native pooling. For diagnosis use `-PtdProbe.carveTrace=x,z,radius`
on fresh chunks and inspect `[SR-STACK]`; saved water alone cannot identify which
native grade adjustment caused a pocket.

V4 bank finishing handles two distinct cases. A narrow raster corner lacking a
local downhill channel connection gets a one-block soil excavation; native water
fills it without adding a source. Other shallow lateral openings receive a soil
crest with one block of freeboard for settling at steps. Dry cliff-side gaps may
need up to six blocks of supported fill; never overwrite existing fluid or solid
non-soil material. Check each highest incoming arm separately: a connected lower/equal arm,
or an uphill-only detour, must not hide a disconnected upstream arm. Dry tall
grass can occupy both blocks of a bank opening, so checking for air alone misses
it. Both operations preserve native structure/biome protection and skip lakes,
sources, outlets and existing fluid blocks. They run only during v4 generation.
Equal-height disconnected arms also need the corner; a sole arm is not a gap.

The bank regression oracle must check **both** newly inundated grass and actual
downhill connectivity. Some native diagonal gaps were previously joined only by
water spilling over grass; blocking that spill alone dams the river. Compare the
footprint reachable from the same mainstem entry separately from disconnected
aquifer water elsewhere in a scanned vertical volume. The full-volume grass
audit remains a separate check; lowering its count alone cannot prove containment.

V4 validation (seed 6187795302574383407, scale 5, Streams 2.13.5): the fixed
50-transect comparison recorded 266 to 116 river encounters, with median gaps
95 to 219 blocks. These are sample results, not a universal spacing guarantee.
The two retained coastal routes (1,559 and 3,104 blocks of planned length) passed
strict face-connected, nonascending saved-water traversal from their first wet
headwater sample to sea. All 18 inland bank boxes had zero outside-channel wet
grass after fluid ticks and restart. Saved graphs/profile remained byte-identical
with the current enable flag set false. Lake regressions separately passed the
gross-footprint oracle above. Actual client views of narrow headwaters, a major
confluence and the marine mouth were inspected; this remains block-based native
Streams flow, not a sediment/erosion or discharge simulation.

### V3

V2's high accumulation threshold removed the fine
headwater network along with excess coastal channels. V3 restores the native
minimum of 6 (preserving larger native overrides), uses growth multiplier 1,
and expands the routing plate to 5,120 blocks at scale 5. Width remains tied to
accumulation with 45% of the native width coefficient. Distances below are
implementation targets, not universal real-river dimensions.

The selector operates on the **plate-local** native directed graph before its
indices and persistent cache are rebuilt. It can reject a short complete
single-terminal coastal component (mainstem below 0.375 plate scales), while
preserving components touching lakes or the plate boundary. On valid coastal
trees it also prunes short source leaves below 0.0625 plate scales in one pass,
keeping at least one incoming branch. Each candidate leaf, including its
collapsed self geometry, must avoid protected lake/boundary reaches. Thus a
lake elsewhere downstream does not preserve every tiny twig. Unknown,
cyclic and multiple-terminal components remain untouched. This is conservative
local selection, not a globally routed drainage-area model.

Native node identity is `Math.round(coordinate * 16)`. Rounded parallel geometry
must not create extra tributaries; collapsed self-edges can be native connection
placeholders. After selection, retain original sink objects/order wherever
retained endpoint geometry still supports them; do not reconstruct native sink
semantics from a simplified graph. Lake metadata and relief are preserved.

Large plates caused repeated TD tile reconstruction with the 64-entry cache.
V3 uses a bounded 512-entry heightmap cache; server cleanup restores 64. This is
an entry limit, not a bound on all caller-held or pending tile memory. Geometry
and biome calculations are unchanged.

The design follows the importance of small headwaters in real networks
([EPA](https://www.epa.gov/cwa-404/learn-about-streams)) and upstream catchment
connectivity ([USGS](https://water.usgs.gov/themes/hydrofabric/)). Hydraulic
geometry relates width to discharge, with site-dependent coefficients
([USGS](https://pubs.usgs.gov/pp/0252/report.pdf)); neither a universal minimum
width nor fixed mouth spacing follows from those sources. CSV widths are plan
widths; prove actual wetted widths from saved blocks separately.

V3 scale-5 validation (seed 6187795302574383407, Streams 2.13.5): fresh candidate
`build/watershed-v3-validation/worlds-c3/natural` completed two directed coastal
routes of 1,559 and 3,104 planned blocks. Saved FULL chunks contained downhill
water paths of 1,802 and 3,242 positions respectively, allowing face neighbours
and one-block descending edge cascades. All 24-block-spaced samples with plan
width at least 2 found nearby actual water. The first 25–250 blocks had sampled
wetted-width medians of 2.5 and 3.5 blocks; the second route also crossed a
25-block-wide water section. These are raster water transects, not bankfull
measurements or a claim that every headwater stays narrow. The successful paths
use known FULL chunks; the search also encountered three missing/unfinished
neighbour chunks, which were not treated as water.

All 1,157 selected FULL chunks became tickable and advanced 100 server ticks;
native source, confluence, terminal and flow checks passed. Restart with the
opposite opt-out flag retained profile 3, matched the topology snapshot and
preserved all four native network files plus the marker byte-for-byte.
Evidence: `physical-water.json`, `v3-physical.log`, `v3-restart-verified.json` in
that validation directory. A source-to-terminal water path alone does not prove
that every terminal in the world reaches an ocean.

In the same 3,072-block-square plan window, length-weighted width below 8 blocks
increased from 3.0% (v2) to 68.4% (v3). Marine-adjacent terminal counts were 4
and 6, compared with 19 in the original v1 fixture. Boundary protection leaves
one 138-block coastal stream; this is not a universal minimum length or mouth
spacing guarantee. `river_routes.py` reports the largest source-to-terminal
**shortest directed path** per marine terminal, including cyclic/multiple-outlet
graphs; `river_hierarchy.py` restricts its basin-length metrics to valid DAGs.
Do not equate their outlet subsets or label planned widths as physical water.

The production CUDA JAR (without diagnostic classes) also passed the NeoForge
build and Fabric Java compilation. A separate Prism instance/world named
`TD Watershed Rivers v3` was installed from the verified saved chunks; actual F2
screenshots were inspected at the thin headwater, confluence and estuary
(`in-game-headwater.png`, `in-game-confluence.png`, `in-game-estuary.png`).
The estuary camera is approximately (-2580,115,260), yaw 165, pitch 30.
The native endpoint at (-2529,62,217) extends seaward beyond the visible shore
crossing: framing only that endpoint misses the river mouth upstream to its west.
F1 hides the HUD **and prevents this client from opening chat**; restore it
before issuing observation commands. Use Save and Quit for integrated-server
persistence; its command dispatcher does not expose `save-all flush`.

### V1과 V2

Frozen **profile v2** raises minimum accumulation to 128 and the
growth multiplier to at least 2 (effective threshold 256 with native
`growFromWater=true`). These are summed upstream wetness/grid-cell units, not
square kilometres or a promised mouth spacing. The native drainage selection
removes insufficiently supplied channels before geometry, retaining native
downstream routing rather than cutting connected graph segments after carving.
The nominal ocean source-chain minimum is 640 blocks at scales 1/2 and 1,600
at scale 5. Native dry/lake/junction exemptions remain. Width still follows
the square root of accumulated drainage area, but its coefficient is halved;
the base width and maximum remain intact. Slope-driven widening is reduced
from .85 to .25 and delta-mouth strength from .10 to .02. This targets excessive
minor-channel/estuary width without assigning every river the same width.
Neither global basin rerouting across Streams plates nor a universal fixed
distance between mouths is introduced.

Existing **profile v1/v2** worlds keep their previous configuration and
`td-natural-v1`/`td-natural-v2` caches; v3 uses `td-natural-v3`, and v4 uses
`td-natural-v4`. Never move native graphs between these namespaces in a player
world. Synthetic bank-only controls may copy a graph solely to isolate carving;
they are not generation or playable-world acceptance evidence.

For lateral-spread regression checks, `-PtdProbe.containmentAudit=true` freezes
game ticks at server start, generates a fixed FULL chunk cohort, snapshots dry
grass and water, schedules ordinary fluid ticks, then verifies at least 200
actual game ticks. Existing submerged channel substrate is reported separately
from newly inundated dry grass and water over outside-channel grass. Successful
Gradle exit alone is not success: inspect `river_containment_audit.status` and
`td-containment-comparison.json`. `containmentDetails=true` adds bounded native
plan and block-state neighborhoods for diagnosis. Use fresh terrain to test
carving; a restart cannot exercise generation-only bank corrections.

`test_natural_adapter.py --frozen-jar PATH` additionally compares saved profiles
1–3 against a preserved production binary at scales 2, 5 and 6 for every supplied
native JAR. Without this explicit artifact, the tool reports that comparison as
skipped; its native layout and adapter checks still run.
The persisted version and namespace provide isolation: native graph loading
warns about a fingerprint mismatch but still accepts that graph. A fingerprint
is not a fail-closed migration barrier. Never switch an already generated
world's marker to a newer version.
Create a fresh world to inspect the new profile.

Profile v1 raises the native accumulation minimum from 6 to at least 24 and
raises the growth threshold multiplier to at least 1. Coastal minimum chain
length is 256 blocks at scales 1/2, scaled to 640 at scale 5, converted to native
grid nodes with ceiling division. This is a nominal grid-chain threshold, not a
measured shoreline setback. Scope 1 targets ocean source chains and preserves
tributary/lake joins; native dry-channel exceptions still apply. Confinement
follows low terrain after native meandering. Native terrain/climate hydraulic
shaping provides asymmetric beds and variable widths; reduced bar/delta strength
avoids making every lowland river a braid. `streamDepth` is capped at 0.12 of
full width (native bed shaping still varies it); existing native maximum width
and world-scale policy remain the bounds. Global Streams TOML is not edited.

The grade module preserves x/z, widths, speeds, topology and exact grades at
sources, outlets and junctions. It only lowers gentle unbranched chain kinks,
by at most one additional block, and skips lake approaches, steep or invalid
chains. It never flattens TD mountains to force a level river. This is bounded
grade smoothing, **not a continuous sub-block water renderer** or a hydraulic
simulation: native integer water levels and natural terrain drops remain.
No periodic eight-block drop pattern or fluid-tick settling is introduced.
Major floodplain creation, erosion history and full-size 100+ block rivers are
outside the currently audited native geometry envelope.

Native graph files for v1 use `streamsreflowing/minecraft_overworld/td-natural-v1/`.
The native seed/config fingerprint is diagnostic, not a load rejection. Do not change the profile's
algorithm/constants in place for released worlds: introduce a new saved version,
cache namespace and matching flow-cache fingerprint, retaining the old policy.
Streams config/model/scale changes likewise need fresh comparison worlds.

Before adding an upgraded Streams version to the audited allowlist, run
`python tools/streams_probe/test_natural_adapter.py` against the actual JAR,
then run a fresh-world and restart topology/tick probe. Public config and assembly
checks reduce porting work; they do not promise automatic future compatibility.
Use `--jar VERSION=PATH` (repeatable) and `--java-home PATH` to check other local
artifacts without editing the test. Review the actual constructor injection sites
and retained network metadata before changing the version allowlist.
Do not use `DeadEndResolver` for coastal thinning: in 2.13.5 it admits otherwise
discarded no-water dead ends, rather than filtering normal marine outlets.

For a same-seed comparison, `prepare-natural-comparison.py --template-world WORLD
--output NEW_DIRECTORY` stages two chunk-empty dedicated worlds, retaining TD
scale and datapacks and copying no old river caches. Run the baseline with
`-PtdRiver.natural=false` and natural with `-PtdRiver.natural=true` through the
probe init script on their first load. Add `-PtdProbe.naturalRiverAudit=true`
and the same `topologyCenterX/Z` plus `naturalRadius` (default 768) to export
`td-natural-river-network.csv` and the effective profile. `river_metrics.py CSV
--bounds MIN_X MIN_Z MAX_X MAX_Z --baseline BASELINE_CSV` compares clipped plan
length density and widths; repeated `--transect X1 Z1 X2 Z2` counts centerline
crossings. Plan crossings are not a physical walking/water audit. Keep the
existing topology, marine-connectivity and 100-tick checks for actual blocks.
`naturalCenterX/Z` can place the export separately from the physical topology
probe. With `naturalCoastAudit=true`, `td-natural-coast-terminals.csv` lists
downstream graph terminals in those bounds. `marineWithin32=true` additionally
requires a grade at most sea level + 2 and a sampled original TD marine-mask
column within 32 blocks. These are marine-adjacent **planned** terminals, not
confirmed physical mouths; lake/sea connectivity still needs the block audit.
`naturalPlanOnly=true` stops after the export and explicitly reports zero physical
chunks checked. `river_hierarchy.py` measures width-length distributions and
source-to-first-confluence paths using full exported topology before clipping.
`saved_water.py` reads actual FULL Anvil chunks and samples water transects;
missing or unfinished chunks cannot establish a dry-channel defect.
For long physical routes, `chunksFile` accepts a UTF-8 file with `X,Z` chunk
coordinates separated by semicolons or newlines, avoiding command-line length
limits. It is mutually exclusive with `chunks`.
`river_routes.py` reconstructs directed source-to-terminal shortest paths even
where braids/cycles prevent simple tree statistics. Its reported maximum is
the largest of those shortest paths, not a longest simple path or basin size.
In Windows PowerShell, quote complete Gradle properties such as
`'-Pneoforge_version=21.1.249'`; an unquoted dotted value can become `21` and
incorrectly trigger the plugin's newer-Minecraft fallback.

Validated v1 fixture: Streams 2.13.5 + C2ME, seed `6187795302574383407`, scale 5,
bounds X `-4341..-2805`, Z `-676..860`. Same-seed plan length fell from 20,073 to
10,098 blocks (49.7%); in-bounds source nodes from 143 to 29. Two fixed horizontal
centerline transects at Z 600/700 crossed 16/10 channels before and 9/6 after.
These are plan measurements, not a walking or all-seeds aesthetic claim.
Four actual source/junction/outlet/flow chunks passed topology and 100 ticks on
first generation and restart. Restart with the opposite JVM opt-out retained
enabled v1; the profile, network CSV and four native graph files kept identical
SHA-256 values. Marine validation found 32/32 sampled planned centers wet and
physical terminal water on TD's ocean mask at `-3575,62,701`; the direct biome
was beach, so this is the `td_marine_mask_connection` result, not the stricter
direct-ocean-biome result or a full continuous source-to-sea route proof.
Evidence is under `build/natural-river-validation/`; it is not packaged.

V2 coastal acceptance (same seed, scale 5, Streams 2.13.5 + C2ME): expanded
bounds X `-5036..-1964`, Z `-936..2136` contain 19 marine-adjacent planned
terminals in v1 and 4 in v2. Two fixed plan transects at Z 600/700 change
13/12 crossings to 2/1. Plan length changes 19,393 to 5,691 blocks. The same
central mouth at `-3571,704` changes full planned width 59.5 to 19.4 blocks;
do not compare terminal median widths as though the removed minor streams
were still in the sample. One pair of retained terminals is about 51 blocks
apart; there is no hard universal minimum spacing.

The v2 physical run generated 331 selected FULL chunks, passed topology and
100 ticks, and retained identical profile/native graph hashes after restart
with the opposite JVM opt-out. A saved-block search found an 871-position
downhill water path from `-3620,91,243` to `-3571,62,704`, through 55 FULL
chunks, without missing chunks or a search-budget cutoff. Descending corner
steps are allowed for native one-block cascades. Marine sampling was 25/25
wet and separately reached TD's original marine mask at `-3575,62,701`.
The path search bounds must cover the actual planned bend (X reaches -3425);
the earlier narrower X bound cut off that bend and was not a connectivity
failure. v1 marker/four pre-existing network files also retained exact hashes
when loaded by the new code. Evidence, plan plots and measured-block maps are
under `build/coastal-v2-validation/`; plots are not in-game screenshots.
The production CUDA JAR was also launched in the separate Prism
`TD-Streams-Coastal-v2` instance with Sodium and Xaero's World Map. Actual
in-game inspection covered the central estuary, an upstream bend and the
remaining nearby mouth pair; F2 captures are `in-game-estuary.png` and
`in-game-mainstem.png` in that evidence directory. Existing player instances
and worlds were not overwritten.

[초기 시험 환경과 측정값](checks.md#legacy-integration-and-previous-validation)
