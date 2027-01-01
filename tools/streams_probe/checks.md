# Streams 성능 측정과 개별 검사

[이전 월드 재현](README.md) · [당시 버전별 수치](profiles.md) · [현재 검사 절차](../../docs/validation.md)

아래 항목은 Streams를 사용한 검사 환경에 한합니다. 실제 측정값은 당시 설정과 입력을 함께 확인하세요.

## Chunk performance checks

`tdProbe.performanceAudit=true` runs cold and repeated density/biome queries in
isolated preview scopes. `tdProbe.performanceParity=true` additionally compares
every cell of sampled 16x16 regions against the original configured full-tile
result, including raw short heights and all ecology fields. Cover scales 1–6,
negative coordinates, tile edges, land and water. The first small-native-read
implementation changed a height by one block: `WorldPipeline.get` reconstruction
is sensitive to request shape. Preserve the original native bounds and halo;
crop outputs afterward. Coordinate-invariant test fixtures cannot establish this
property, so retain the native-model differential check.

`tdInference.legacySampling=true` restores full-tile sampling for comparison.
`tdInference.metrics=true` enables model-session creation, native execution,
input preparation and output-copy wall times. Provider shutdown summaries report
cache reuse, shared requests, evictions and queue durations. The shared native
lane remains serial; priorities cannot cross seed-mutation barriers, and a bounded
urgent streak lets background work progress. Native reference arrays have both
32 MiB and eight-entry limits, separate from complete and partial output caches.

For Incendium, `tdProbe.incendiumAudit=true` waits for exactly one helper, the
permanent origin ticket, and release of the temporary ticket. Compare with
`tdIncendium.deferOrigin=false`. `ServerChunkCache.getChunkFuture` itself blocks
on the server thread; use a region ticket with nonblocking chunk/entity-readiness
checks instead. Only exact audited function bodies are intercepted. Helper-based
Incendium actions may be unavailable until origin readiness; total background
generation is not removed. Unknown function bodies retain their original behavior.

Always validate diagnostic receipts as well as JVM exit:

```text
python tools/streams_probe/check_receipts.py path/to/run.log --require terrain_performance_audit
```

Gradle can report success after a diagnostic emits a fatal/error receipt. GPU
residency comparisons also need VRAM sampling during active inference; an idle
sample is not a peak measurement. Dedicated-server headroom does not certify a
full client with shaders and resource packs.

### 하천과 바이옴 계산

Streams bank and raster adapters cache reflective method metadata, never engine,
world, lake or plan results. Shallow-bank protection rejects non-soil writes before
querying the 26-column water envelope. Preserve the complete maximum-water fold:
an early exit can change the existing integer-boundary behavior. Focused checks:
`python -B tools/streams_probe/test_shallow_banks.py --benchmark` and
`python -B tools/streams_probe/test_river_raster.py`. These use small API stubs;
native topology and tick receipts are still required after adapter changes.

`MacroBiomeContext` reuses regional anchor geometry and derived climate samples
within one build. Samples remain lazy because unselected neighboring anchors can
fall outside the field halo. Preserve neighbor traversal, strict tie order and
floating-point expressions. `python -B tools/test_macro_context.py --benchmark`
compares all context fields bit-for-bit against the frozen previous algorithm
at scales 1–6, including negative boundaries and an exact anchor tie. Its warmed
256×256 timings measure only that calculation, not chunk throughput.

The latent stage already batches up to four windows per request. The pinned coarse
and decoder model input metadata declares dynamic batch dimensions, but their
current Java callers use batch size one. Use
`python -B tools/inference_bench/run_cuda_batch_bench.py --models decoder --warmup 3 --runs 7`
for CUDA feasibility measurements. Production decoder inputs are **256x256**;
coarse/base inputs are 64x64. A decoder benchmark at 64x64 is not representative.
On the local RTX 5060 Laptop, the production-size decoder measured 55.72 ms/sample
at N=1 versus 57.86–58.28 ms/sample at N=2/4/8. Fixed N=8 also wastes work on sparse
tail requests. Decoder batching was rejected; its experimental runtime changes
were removed. CUDA results differ between batch shapes, so metadata alone proves
neither a speedup nor numeric parity. Resident models (`offload_models=false`)
were already enabled in the local October 22 performance fixture.

The benchmark records actual input/output metadata, complete-call medians, and
bitwise differences against scalar calls. Keep CUDA/probe/CPU benchmarks exclusive.
Its isolated single-model timings exclude Minecraft, other resident models and shaders.
See ONNX Runtime's [CUDA provider documentation](https://onnxruntime.ai/docs/execution-providers/CUDA-ExecutionProvider.html)
and [I/O binding guidance](https://onnxruntime.ai/docs/performance/tune-performance/iobinding.html):
CUDA graphs and device-bound outputs require additional runtime integration; adding
provider flags alone does not remove transfers from this Java pipeline.

Streams 2.13.8 demanded builds can execute on `streamsreflowing-prefetch`:
the thread name alone does not identify speculative work. Preserve the captured
`LowResGrid$PrioritizedTask` priority (0 urgent, 1 background) across its worker
boundary and scope `BuildGate.asDemanded` likewise. Run
`python tools/streams_probe/test_sampler_priority.py` to audit these version-gated
hooks against the installed binary.

Bound Streams density scans reuse exact ground heights through a scoped weak
tile cursor. The cursor retains full query bounds and bypasses repeated provider
lookups for each Y value; provider hit counters therefore no longer count those
cursor reads. Do not interpret their reduction as an equal wall-time speedup.
`python tools/test_terrain_sampling.py` checks parity, invalidation and priority
scope cleanup. Validate mixin application, login, chunk progress and shutdown
separately in a copied full client; a successful build does not establish that an
intermittent exit hang is fixed.

### 실행 옵션과 결과 비교

The opt-in init script forwards `-PtdInference.*` and `-PtdIncendium.*` to
`td.inference.*` and `td.incendium.*` system properties. Use
`-PtdProbe.performanceAudit=true` with `-PtdProbe.performanceParity=true` and
`-PtdProbe.performanceScales=1,2,3,4,5,6` for native sampling parity; check the
TerrainPerformanceAudit for fixture coordinates and emitted receipts.
Full-tile biome derivation is the production default. New saved world settings
enable `fast_ground_sampling`, separating height-only requests from classification.
The original macro/padded reference dimensions remain authoritative;
`ExactLaplacianCrop` restricts residual support, preserves resize and blur operation
order, and currently still reads the full low-frequency field. It does not imply
that all latent/base inference is eliminated. Keep ground entries/pending work
separate from complete biome/ecology entries, and invalidate weak hints on clear,
eviction or complete-tile replacement. Old settings missing the field use the
previous complete path. The probe-only `--fast-ground true|false` override permits
matched fresh-fixture comparisons without changing the saved choice.

`python -B tools/test_laplacian_crop.py` checks raw float bits against the full
Laplacian path. `python -B tools/test_terrain_sampling.py` checks scale 1–6 height
parity, cache lifetime/coalescing and complete-tile promotion using a deterministic
pipeline fixture. `--terrain-parity` additionally requests native preview/full
parity at scales 1–6; its extra workload must not enter a speed comparison.
`--cpu-profile` adds a 100 ms CPU-delta weighted Java stack sampler after the
preview audit. Inspect its fresh `terrain_cpu_profile` receipt; sampled weights
are estimates, and profiling overhead also invalidates timing comparisons.

Explicitly pass
`-PtdInference.legacySampling=false` to exercise experimental partial sampling.
The latter passed sparse parity but regressed dense Streams startup: repeated
large reference reconstruction dominated watchdog stacks. The cache regression
test must revisit interleaved regions, not only eight nearby sample points. `-PtdInference.metrics=true` enables ONNX session/run counters.

Matched October 22 CUDA/Streams runs (scale 2, seed 6187795302574383407,
eight external mods including C2ME) measured 105.074 s for the original probe
and 68.727 / 67.710 s for the final optimized source, about 35% less elapsed time.
The final pair has identical source hashes; all three match 61 fixture input
hashes, fresh river/chunk caches, start coordinates and selected chunk order.
This times route discovery, chunk generation and topology/tick checks, excludes
server/model startup, and is not four-chunk throughput or a full-modpack result.
The original baseline has one run and no complete source snapshot. Sampled TD
height/biome columns matched; native `surfaceY` differed, so this is not full
block equivalence. See `build/chunk-speed-oct22/validation-speed2.json` and the
retained fixtures for receipts, start/end counters and field-by-field differences.

The October 22 CPU stack profile exposed repeated `tile_size` parsing and
`InferenceExecutor.Scope.requireOpen` monitor acquisition in density sampling.
Configuration is immutable after static initialization, so tile size is resolved
once. Lifecycle flags are volatile for cached reads; task admission, closure and
queue mutation remain under the same lock. Validate config defaults/overrides with
`python -B tools/test_config_tile_size.py` and cancellation/draining with
`python -B tools/test_terrain_sampling.py`. CPU sample weights are not elapsed-time
savings; repeat the matched native probe after changing these paths.

The probe's `inference_metrics_start` / `inference_metrics` values are cumulative
snapshots, with per-model/batch timings in `onnxByModel`, while `complete`
reports elapsed time from the probe start. Use matching start/end deltas before
using those counters to calculate a phase percentage or an upper bound on speedup;
do not add overlapping provider/executor/ONNX durations.

Native inference must retain the original full reference query bounds: shrinking
those bounds can change Laplacian floating-point results and round a height to a
different block. Crop derived outputs only, with the original interpolation order.
The strict audit compares heights, vanilla/Terralith IDs and all ecology samples,
including land fixtures and negative tile boundaries.

The Incendium audit uses `-PtdProbe.incendiumAudit=true`; compare with
`-PtdIncendium.deferOrigin=false` in a separate fixture. Check one helper,
persistent origin ticket, removed temporary ticket and server callback latency.
Helper-dependent Incendium features wait until the origin is ready.

Keep user worlds out of these fixtures. Measure VRAM with the real shader-enabled
client before generalizing isolated server figures. On restricted Windows runners,
Gradle dependency JAR access denial can also surface as BootstrapLauncher
NoSuchElementException; use the approved local execution context rather than
changing mod dependencies to work around the sandbox.


Repeated full-tile reads use one weak recent-entry hint per worker. Reuse requires
matching provider, bounds, scale and invalidation generation; evicted entries are
marked invalid. Previews retain their own cache. `td.inference.recentTileCache=false`
disables the hint for comparison. Hit counts still count every hit (LongAdder is
an approximate concurrent snapshot); recency is refreshed every 64 consecutive
hint hits. Run `python -B tools/test_terrain_sampling.py --benchmark` for warmed
lookup cost only, not chunks/second or full client loading performance.

Use the `Terrain cache before river cleanup` receipt for gameplay cache capacity
and evictions. The later shutdown snapshot follows the 512-to-64 capacity shrink
and can otherwise be mistaken for gameplay cache thrashing.

## 식생과 해안

Greeneries sand guards do not suppress ordinary grass/fern on dirt, grass blocks
or podzol. Test against the installed mod with `test_greeneries_compat.py`. TD's
EcoGroundcoverFeature directly places vanilla species, while Greeneries additional
species depend on its biome tags; fewer visible variants alone do not establish
lower placement density. Non-sand placements skip the guard's biome lookup.

Ecotone regression: `-PtdProbe.locateBiomeAudit=true` compares bounded native
biome searches with and without request-local reuse, including full position/Y.
`run_suite.py --aquatic-placement-audit` enables both
`-PtdProbe.aquaticPlacementFixture=true` and `-PtdProbe.aquaticPlacementAudit=true`
and requires both passed receipts, including physical vanilla/Streams short/tall
seagrass and standalone/coral-feature sea-pickle writes. The fixture temporarily
prepares and restores sky columns in already-loaded test chunks; pickles use a
five-block-deep coral column and a biome proxy (warm ocean versus nonmarine) without
editing saved biomes. Explicit chunks or block sites are required. Before Gradle,
the suite compiles the current pure production policy and checks the actual saved
world seed (or explicit numeric seed for an uninitialized world) for an accepted
colony among requested chunks in the first chunk's 3x3 search neighbourhood. It
uses the fixture's shared five-block depth and conservative full exposure; no
candidate stops the launch. `--preflight-only` also runs this check. This establishes
a policy-eligible site, not clear physical sky columns or successful native writes;
the runtime fixture still verifies those. An empty patch is not an injection failure.
This fixture proves hook behavior, not landscape appearance or physical wave exposure.

Beach modifiers must use `eco_beach_surface` with constant count 1. Merely giving
an empty-placement alias another registry key does not separate it: Minecraft's
FeatureSorter keys PlacedFeature record values by equality. With Streams water
skin this creates opposite land/beach ordering and a runtime feature cycle.
`test_beach_order.py` covers the reduced cycle; generate fresh mixed beach/land
chunks with installed modifiers for runtime confirmation. Constant count 1 keeps
the origin and consumes no RNG. Saved FULL chunks can hide this failure.

## Fast locate integration regression

Use the probe init script with `-PtdProbe.fastLocateAudit=true`
and `-PtdProbe.fastLocateOnly=true` against an isolated natural-world fixture with
structure generation enabled. `FastLocateAudit` dispatches the actual command,
rechecks returned biome coordinates through the normal biome source, verifies an
actual shipwreck start, and checks unsupported placements, busy state and cancel.
Require the `fast_locate_audit` receipt with `check_receipts.py`; a Gradle success
alone does not mean the audit passed. Candidate exhaustion is valid command behavior
but fails this particular positive-result fixture. Keep cold and warm observations
separate when reporting speed.

`run_suite.py --biome-locate-benchmark` measures time from issuing each biome
command to its result message, then checks each hit against the normal biome
source. Use matching fresh fixtures from the boreal forest survey (seed
`-4246927325587241764`, scale 1). The sequence starts with boreal forest,
riparian forest and a repeat at `-7792, 176`, followed by an ecology tag and
temperate forest at `32256, -32768`. It also searches for tropical forest and
desert from the original boreal site with radius 65536. Check the seven outcomes,
horizontal distances and times in
`biome_locate_benchmark`. The first search can overlap spawn generation.
After those timed commands, the probe runs a 45-second all-biome collection from
a fresh origin. It checks live and final rows, coordinate actions, individual
biome IDs and the final found count, then cancels a second job before any rows
can appear. It repeats the survey with the same time limit and requires the
previously confirmed biomes to appear again. The `collection` and
`repeatCollection` receipts include verified IDs, `storedIds` (FULL chunk witnesses labeled `생성된 청크에서 확인`),
`missing`, and times to first discovery and summary. Source rows are checked at the
reported quart through the generator's active biome source, not just its TD delegate.
Stored rows are checked against the loaded chunk or the indexed quart in a saved section.

At scale 6 on that seed, the receipt must instead contain `scale: 6` and **zero**
single-target searches. The probe compares the runtime scale with `input-manifest.json`.
The first timed locate is `/td-locate biomes 131072 45` at `(150000, 128, -150000)`;
scale 1 still uses 65536 for collection. Each receipt records the radius,
`maxAxisDisplacement` (used for the square range check), `maxHorizontalDistance`
(Euclidean, rounded to blocks), and `idsBeyond65536` (outside the old square).
the default radius remains 32768. The cold goal is **all distinct active outputs** and
`totalMs <= 45000` in the first `collection`. The prior 23/23 measured only the native
ecology subset. In natural mode the expected source palette also includes the four
vanilla ocean fallbacks, three vanilla shores, Terralith gravel beach, deep warm ocean
and caves, plus applicable installed regional overlays. A showcase retains only its
named ecology biome and its own marine/shore outputs. Count injector additions when
the generator is wrapped; don't count the entire registry or TD's conservative
`possibleBiomes`. Legacy presets have different producers.

The command also considers Streams' configured river/lake relabeling and accepts
additional IDs actually indexed in sampled FULL chunks. River candidates are not
evidence that a channel exists in this box. The survey bounds existing-chunk reads;
it does not generate chunks to manufacture river evidence. The fresh, distant box
may have no stored river witness even when the writer is enabled. Compare `ids`,
`missing`, `eligible`, `totalMs` and `allWithin45s`; a passing validation with a
partial list is **not** attainment of the goal. `repeatCollection` is a separate
warm run with its own budget, not extra time credited to the cold run. This scope
change is for `biomes`, not the legacy single-target `biome` or structure commands.

Remote asynchronous `STRUCTURE_STARTS` requests need a dedicated ticket until
verification/drain completes: vanilla `UNKNOWN` tickets expire after one tick.
The native C2ME fixture reproduced an unloaded `ChunkResult` without that ticket.
Release the ticket and job ownership together on the server thread, or an old
cleanup can remove a new job's same-chunk ticket. Retest the native command after
changing this lifecycle; planner-only Java tests do not exercise it.

For ordinary Async Locator searches, use `-PtdProbe.asyncLocateAudit=true`
with `-PtdProbe.asyncLocateOnly=true` and
`'-PtdProbe.asyncLocateStructure=#minecraft:village'`. Install the real Async
Locator JAR in the isolated fixture. Require the `async_locate_audit` receipt:
locked speculative probes must do no terrain work, unlocked probes must still
run, and the returned structure must have a valid start. The audit closes locate
admission at the end, so do not combine it with subsequent locate tests. Server
callback latency demonstrates responsiveness in this fixture, not full-pack TPS.

Async Locator synchronizes both `StructureCheck.checkStart` and structure-load
updates. Native terrain inference inside the speculative check can therefore
stall the server even though locate itself runs on a worker. Test this lock path
as well as the chunk-future bridge after changing either adapter.

## 수변 식생과 눈

`-PtdProbe.bankWidthAudit=true` exports loaded bank columns; its receipt confirms
execution only. Compare fresh-region CSVs for relief of raised dry soil, retained
channel water and unchanged narrow-bank geometry. Pair with `containmentAudit`
at the target bounds to exercise actual fluid ticks. Cached FULL chunks do not
test generation changes. Reuse model assets and Streams plans in a new fixture,
but do not copy region, entity or POI files.

`-PtdProbe.vegetationSnowAudit=true` counts actual Greeneries grass/fern blocks
and runs the registered Snow Under Trees feature on restored test columns.
Require `vegetation_snow_fixture` to pass dry-floor, planted-floor, warm-biome,
water and restoration controls. A warm natural cohort is inconclusive for
natural snow coverage; the controlled fixture separately verifies the canopy
hook with the installed Snow! Real Magic! adapter.
The canopy fixture starts with two bare branch tiers and invokes vanilla top-layer
snow followed by Snow Under Trees. Require the floor and crown masks to agree with
local climate despite forced warm/cold biome labels, plus plant preservation,
fluid/light/support guards, idempotence, and vanilla freezing controls. Run warm
and cold cohorts so `eligibleSites` exercises both outcomes. Reload completed
chunks before fixtures because generation tickets may have expired.

The Greeneries fixture also calls the registered common red-fescue placed feature
over real open and leaf-covered grass floors, using identical random seeds.
Require equal positive density/species counts, zero on sand/water, and restoration.
Run it in a temperate biome so the native biome filter permits this feature.

`-PtdProbe.greeneriesDensityAudit=true` requires Greeneries 1.0.3, Terrain Slabs
3.1.2 with vegetation enabled, and Immersive Weathering 1.0.5 in the test fixture.
Require `greeneries_density_fixture` to pass: 2,000 native-provider candidates per
substrate, all 15 ecology biomes with each native feature present exactly once,
base/non-TD calls unthinned, and real short/tall plant survival on full soils and
bottom/top/double slabs. The proxy BlockGetter exercises Terrain Slabs' non-server
render-offset branch; this verifies the offset math, not an in-game screenshot.
Neighbor updates, removal of support, waterlogging and fixture restoration are
checked. Also generate a fresh chunk to detect feature-order cycles hidden by
saved FULL chunks. Counts measure accepted attempts, not final landscape coverage.

The fixture enters the native `Feature.place` with its original config/provider
for soil/survival trials. Streams 2.13.8's `ConfiguredFeatureMixin` vetoes synthetic
platforms anywhere in protected river columns, even well above the water; routing
those trials through `ConfiguredFeature.place` produced zero for every substrate
and for unscoped/non-TD controls. `configuredBaseline:false` together with
`isolatedBaseline:true` records this distinction. Production river exclusion is
unchanged. The fixture also checks native provider identity, original flowers,
base-before-addition order, and absence of simultaneous climate groundcover.

For the optional Nature X depth bridge, use `client-flow.init.gradle` with the
audited Continuity JAR in an isolated client directory and cached model assets.
Set `-Dtd.cattailDepthAudit=true -Dtd.cattailDepthAudit.exit=true`; require
`[TD-CATTAIL-AUDIT] PASS`, not just a successful Gradle exit. This exercises actual
transformed Continuity properties/predicates at the title screen, including all
five paired rules, different elevations, half/full/deep water and unrelated CTM.
The controlled biome must be non-null: Continuity rejects a null cached biome
before calling its biome predicate. This verifies rendering decisions, not a
full-pack screenshot or shader output.

## 청크 연결 오류

For chunk disconnects, inspect `debug/disconnect-*-client.txt` as well as crash
reports: a failed chunk packet can disconnect singleplayer without a JVM crash.
Fast Noise (`zfastnoise`) `1.0.13+1.21.1+neoforge` writes incompatible local
biome palettes above eight entries. The version-gated `FastNoiseBiomePaletteMixin`
reuses its 64 sampled holders through native biome palette construction before
the invalid data is published; smaller palettes keep the original fast path.
Validate the installed producer, not only vanilla container roundtrips:
`python -B tools/chunk_profile/run.py run NAME --fastnoise-biome-audit` checks the producer's
cardinality boundaries, actual generated chunks and client packet delivery;
the explicit `restart` action verifies the saved biome fingerprint after reopening.
The NeoForge client captures the first failed chunk update per process in
`debug/td-chunk-packet/latest.bin` and `latest.txt` (coordinates and byte count).
This is diagnostic evidence, not recovery; the original exception still propagates.
Normal chunk updates do not copy or write diagnostic payloads.

`-Dtd.paletteWireAudit=true` with `client-flow.init.gradle` runs 63 palette and
21 consecutive section roundtrips with receiver reuse. Require the explicit
`TD-PALETTE-AUDIT PASS` marker and exact state/biome/boundary checks. Passing this
does not rule out a concurrent worldgen mutation. `ChunkFailureCaptureAudit` is
an opt-in malformed-packet test restricted to the copied disconnect fixture;
require `TD-CHUNK-CAPTURE-AUDIT PASS`. Never include diagnostic classes in the
installed production JAR or run the malformed-packet test on an original save.

## Shared cold-climate and river-source regression

Use `-PtdProbe.coldWeatherAudit=true` with both cold and warm completed chunks.
Reload the chunks before auditing: a completed earlier candidate can unload while
another is generated. Require `cold_weather_audit` passed receipts, both eligibility
outcomes, and zero computed windows/provider misses during weather decisions.
Snow Real Magic 12.2.3 reports `12.2.3+neoforge` at runtime; the compatibility gate
must accept that audited build string. Test the transformed SRM method, not just
the helper, since an excluded mixin otherwise passes helper-only tests.
`coldBiomeSpatialAudit` exports actual cached climate/biome/snow samples; it is a
distribution check, not a rendered-world visual acceptance test.

River profile v8 increases native source admission accumulation from 6 to 24;
v1–v7 remain frozen. Conservative border guards can preserve short whole coastal
components, so pruning alone does not guarantee sparse headwaters. Compare native
saved networks with identical seed/scale and separate v7/v8 caches. Never clear or
upgrade an original world's river marker/cache for this comparison.

## Legacy integration and previous validation

This test used **Streams Reflowing 2.13.1**, with Terrain
Diffusion providing the base terrain. Keep Streams rivers, lakes, vegetation and
water-flow settings enabled. The separate finite TD preview must be disabled in
this world; existing preview worlds retain their own configuration and saves.

The NeoForge integration defaults `streams.lazy_prefetch=true` in
`terrain-diffusion-mc.properties`. Version-gated hooks skip only the native origin
warmup and speculative player plate/radius submissions on TD terrain. Native
engine creation, terrain sampling, network generation, carving and flow-tail
updates remain enabled. Background flow grids are admitted only for already
loaded TD chunks; foreground generation/urgent flow callers remain untouched.
Other biome sources retain Streams' normal behavior.
Demanded new watersheds still need computation; this is not instant generation.

For **new TD Overworlds with Streams 2.13.8**, TD now chooses Streams' native
exact host-terrain sampler before either generic calibration pass. The former
form-sampler check visits two 15-by-15 lattices at spacing 211/512 blocks and can
expand to 1,800 candidates; even its ocean classifier requests TD inference.
The second fast-estimator calibration also samples remote terrain. Neither is
needed when the exact host sampler is selected. Native river routing, actual
height/biome queries, carving and flow remain active; required river-domain
generation still has a cold cost. This does not defer calibration to player entry.

`data/terrain_diffusion_streams_exact_v1.txt` pins this choice with the world's
seed and scale before spawn generation. The marker is written only for a genuinely
new world with no prior native Streams state. Existing unmarked worlds retain
their sampler and caches even if they have never initialized Streams. Marked
worlds keep the exact choice across restarts and `streams.lazy_prefetch` changes;
invalid markers or an unsupported Streams version fail before new generation.
The marker must stay with its own world. New exact-mode river layouts need not
match older approximate-calibration layouts, whose accepted height error was
bounded but not zero. No existing river network is migrated.

`python tools/streams_probe/test_startup.py` verifies the installed 2.13.8
bytecode targets and exact-mode branch, and runs JDK-only fresh/legacy/restart,
world-isolation and marker-failure checks. Runtime verification must additionally
measure a fresh engine initialization and first FULL chunks, then check rivers
and flow; JDK checks do not prove mixin application or a wall-clock improvement.

The 2026-10-06 startup repair's scale-1 four-chunk probe improved from 598.7s
to 72.4s (442 to 77 terrain tile requests). Its C2ME river probe passed seven
FULL chunks, source/junction/terminal water and bed checks, and 100 ticks.
A restart matched the persisted topology and passed the enabled-player audit,
but then crashed in `onnxruntime.dll` during JVM exit while the daemon inference
thread was still running. Treat the functional receipts and clean process exit
as separate gates: a `complete=success` receipt does not certify safe shutdown.
The follow-up shutdown repair closes each world's inference admission after
server saving completes, cancels queued work without interrupting native calls,
and waits for the actual worker to return. A cancelled Future alone is not a
drain barrier. Streams callbacks retain their originating provider, so an old
world cannot silently submit into a reopened world's pipeline. Preview sessions
have separate scopes; client teardown drains all scopes and model loading before
`Minecraft.destroy()` reaches `System.exit` (a TAIL injection is too late).
NeoForge scope initialization belongs in `ServerAboutToStartEvent`, because
`ServerStartingEvent` follows level loading.

The CUDA/C2ME runtime audits in `build/shutdown-repair/active-stop.log` and
`build/shutdown-repair/final-active-stop.log` deliberately
submitted active and queued inference after world save. It verified zero active
and queued work after gameplay stop, rejected stale-provider requests, reopened
a different-seed provider in the same JVM, then drained an active preview on
global shutdown. This is a server/process and provider-lifecycle test, not an
interactive client world-switch test. Use the opt-in probe properties
`tdProbe.inferenceShutdownAudit=true` and `tdProbe.inferenceReopenAudit=true`;
require the final `[TD-SHUTDOWN-AUDIT] passed` receipt and a successful JVM exit.
Do not interrupt an active ONNX call or conceal failures with forced exit.
The final run exited with code 0 and no native crash report; NeoForge release
build and installed-JAR hash verification passed. Fabric compilation was not
validated because its offline dependency cache was incomplete. The dedicated
model-loading barrier has a deterministic blocked-constructor harness; a real
startup-abort event and interactive client quit still require runtime coverage.

The natural-biome fixture (`6187795302574383407`, scale 2) has an inland transect
near X=9472: forest around Z=0, woodland around Z=384, grassland around Z=896.
Final fresh-chunk checks covered 20 chunks and 100 ticks with native Streams and
C2ME; the existing native topology baseline matched. Four chunks per transect
site had mean cover 0.67/0.39/0.10 and observed log columns 25/17/7. Grassland
retained grass on 1020 of 1024 tested ground columns. These are bounded samples,
not a guarantee about all seeds or ecosystems.

The coastal repair was checked on 1,024 matching columns: base heights were
identical, exposed cave-water columns fell from 77 to zero, and underground
water remained. Native Streams + C2ME repeated the zero-pond result and passed
source/junction/terminal checks plus 100 ticks across 12 selected chunks. The
native topology snapshot matched after restart. Actual client screenshots also
confirmed gravel shore material, broader biome regions, native river banks,
Sodium rendering and Xaero's map. This is bounded same-seed coverage, not a
guarantee about every biome or seed.

### Verified native integration (2026-09-11)

The Terralith fixture above passed generation and a same-world restart with all
four native Streams generation/flow switches enabled and the standalone preview
disabled. Four selected FULL chunks became tickable and passed another 100 ticks.
Native graph roles and actual water/solid beds were verified at source
`(-1447,64)`, confluence `(-1432,96)` and terminal `(-1416,224)` (X,Z).
The flow sample `(-1425,8)` had two contiguous water blocks above clay at Y=76;
its native planned bed Y=77 was itself water, so the diagnostic records a bounded
physical-bed check separately from exact planned-bed checks at the three roles.
The immutable topology snapshot matched after restart.

The enabled-player audit observed 100 actual server ticks, including 41 checks
past the native cold-join age gate. On the final restart it recorded 33 skipped
player submissions and 486 skipped unloaded background grids, with queue/active
builds both zero and maximum server-task response of 15 ms. These are bounded
fixture measurements, not a guarantee of frame rate or instant new-area loading.
Native cold calibration took 173 seconds on the initial run; the same world's
persisted calibration reduced engine initialization to 17 ms on the final run.

The production JAR was also opened in the separate Prism instance and its native
source, confluence and terminal were inspected with Minecraft F2 screenshots:
`build/visual-review/native-{source,junction,outlet}.png`. Newly requested terrain
continued loading after teleporting. A tagged item placed in the audited flow
column moved from X/Z `-1425.50/7.95` to `-1429.11/6.88` over 25 seconds in the
native plan's flow direction; it was removed after the check. This verifies
physical movement in the sampled stream, not all streams or entity types.
Runtime receipts and logs are in
`build/streams-integration/`; generated evidence is intentionally unversioned.

## Verified result: natural savanna

Tested 2026-09-10 using this working tree, seed `12345`, scale `2`, CUDA, and the
installed Streams config (`wetnessDryFloor=0.02`). No production terrain code was
changed for this test.

- First route discovery selected chunks `(60,29)`, `(61,29)`, `(62,29)`, `(60,30)`.
  Actual generation completed in 166.2 seconds measured from probe start, mostly
  spent initializing/calibrating Streams terrain sampling.
- Reloaded those saved chunks for detailed attribution, then generated the same
  coordinates in a new world with Streams rivers/lakes disabled.
- All 1,024 base heights and natural biome identities matched. Every sampled
  natural biome was `minecraft:savanna`.
- Surface water: **502 columns enabled, 0 disabled**. All 502 enabled columns
  had water below the control's pre-carve terrain boundary. The control disables
  rivers and lakes together, so this attributes the change to Streams waterways
  collectively. It does not distinguish the river feature from the lake feature
  or directly inspect control-block solidity at each enabled water position.
- Representative route area: block X `960..1007`, Z `464..495`; only the four
  named chunks were measured. This proves surface waterway generation works in
  this combination; it does not establish global frequency or visual quality.

Raw local evidence is under `build/streams-probe/`: `savanna-comparison.json`,
`savanna-comparison.png`, each run's receipt/column CSV, and
`minimal-12345/first-generation-receipt.jsonl` for the original planned-route
samples. These generated artifacts are intentionally not versioned.

## Additional isolated runs

All runs use the current local TD source, not an independently verified copy of
the TD jar in the player's instance. Streams is the installed 2.13.1 jar.

| Run | Observed result |
| --- | --- |
| Terralith 2.6.2 + Lithostitched 1.8.0-beta.6 + existing surface compatibility pack | Four chunks completed; 477 surface-water columns; natural biome `terralith:mirage_isles` |
| Same + C2ME 0.4.0-alpha.0.120 | Four chunks completed; 482 surface-water columns; planned routes overlapped actual surface water |
| Synthetic fixed desert, original `wetnessDryFloor=0.02` | No route candidates within the bounded search; incomplete, not a crash |
| Synthetic fixed desert, `wetnessDryFloor=1` | Four chunks completed; 521 surface-water columns; all 1,024 natural-biome samples desert |

The desert pair changes only the copied dry-floor setting. It supports climate
dryness as a cause of missing routes in that synthetic scenario, not a guarantee
that every natural desert will gain a river. `1` was an experimental extreme.
Terralith/C2ME runs establish sampled generation, not identical block placement
between configurations or compatibility with the entire player modpack.

Discovery-based runs call Streams' normal lazy engine factory before generating
chunks. Fixed `-Chunks` runs skip both discovery and this explicit initialization;
use a **fresh enabled world** with fixed coordinates to test ordinary chunk-driven
initialization. Reopening an already generated world cannot establish that.

`natural-init-12345` performed that fresh-world check at the four savanna chunks
above: no route discovery or explicit engine initialization, completion in 144.0
seconds, all 1,024 base heights/biomes matching the disabled control, and again
**502 surface-water columns versus 0**. Evidence:
`build/streams-probe/natural-init-comparison.json` and `.png`. Underground water
counts differed from the discovery-based run; surface results matched. This
supports ordinary chunk-driven placement without claiming full block determinism.

Validation also passed Python compilation, PowerShell parsing, diagnostic Java
compilation, and normal Java compilation without the probe init script.
