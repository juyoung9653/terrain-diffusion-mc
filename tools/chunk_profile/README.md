# Full-modpack chunk generation diagnosis

[공통 검사 절차](../../docs/validation.md) · [습지 조사](#wetland-spatial-audit) · [과거 성능 측정](../../docs/history.md#청크-생성)

아래 `--fresh-streams-3` 예시는 3판을 사용한 이전 측정을 조회할 때만 적용됩니다. 현재 내장 강을 쓰는 월드는 원래 설정을 따릅니다.

## 이전 측정 확인

현재 설치본과 같은 입력으로 끝낸 측정이 있으면 게임을 다시 켜지 않습니다.
아래 명령은 파일을 읽어 계획만 보여 줍니다. 자바 설치 경로도 당시와 같아야 합니다.

```powershell
$env:JAVA_HOME = Join-Path $env:APPDATA 'PrismLauncher/java/temurin-25.0.5.1+2'
python -X utf8 -B tools/chunk_profile/run.py prepare plan1 --fresh-streams-3 '--regions=1024,1024;-768,2032' --side 4 --settle 45 --timeout 1800 --plan
```

마지막 줄은 JSON입니다. `source.name`과 `source.path`가 실제 측정 위치이며
`source.elapsed_seconds`는 구역별 시간입니다. 서로 다른 이름으로 요청해도
같은 기록이 나오면 한 번으로 셉니다. `source.measurement`가 `diagnostic`이면
검증용 기록입니다. `source`가 비어 있으면 조건에 맞는 측정이 없습니다.

- `--plan`은 파일을 쓰거나 검사를 시작하지 않습니다.
- `--offline-only`는 게임을 켜지 않습니다. 일치하는 기록을 찾으면 `reused`,
  없으면 필요한 사전 검사만 거쳐 `offline`을 표시합니다. 습지와 Fast Noise
  검사에는 자바가 필요할 수 있습니다. 위 두 옵션으로 새 이름을 조회할 때는
  `prepare` 한 번에 실행 조건도 함께 적습니다.
- 일반 `prepare`는 같은 입력이 있으면 복사를 미루고 `deferred`를 표시합니다.
  이어서 같은 이름으로 `run`을 요청하면 과거 자료를 확인합니다. 일치하지 않으면
  새 복사본을 준비하고 입력이 여전히 같은지 확인한 뒤에만 게임을 켭니다.
  `prepared`는 복사 완료, `ran`은 실제 새 측정을 뜻합니다.
  이미 측정한 이름에 `run`을 요청하면 당시 준비한 입력을 기준으로 비교합니다.
  설치본이 바뀌었다면 새 이름으로 `prepare`부터 요청하세요.
- 독립 반복이 필요할 때는 `prepare`와 `run` 모두에 `--force`를 붙입니다.
  이미 사용한 이름에는 새 접미사를 붙이므로 준비 결과의 `name`을 사용합니다.
  `restart`는 기존 재접속 조건과 한 번만 허용하는 규칙을 그대로 따릅니다.
- 환경 변수 `MC_TEST_PLAN=1`, `MC_TEST_OFFLINE_ONLY=1`, `MC_TEST_FORCE=1`도
  각각 같은 역할을 합니다. `--plan`과 `--offline-only`가 강제 실행보다 우선합니다.

모드와 설정 파일, 시드와 배율, 진단 모드의 소스와 JAR, 구역 순서, 대기 시간,
자바 옵션, 검증 여부를 확인합니다. 예전 기록에 전체 실행 제한이 없을 때는
마지막으로 기록한 경과 시간이 요청한 제한 안에 있어야 합니다. 새 기록에는
제한값도 저장합니다. 정상 종료와 저장 완료 로그, 실제 저장 청크가 필요합니다.
Streams 3의 월드를 정리했다면 청크와 강 파일을 담은 두 압축본 및 SHA 기록을
검증합니다. 누락되거나 잘못된 자료는 재사용하지 않습니다.
스크린샷, 생성 단계 추적, 재접속 등 별도 절차가 필요한 요청은 새 절차를 따릅니다.

새 측정에는 Java 실행 파일과 JVM, 모듈, 직접 실행에 쓰는 라이브러리와 순서,
실행 명령, 그래픽 드라이버와 CPU 수를 기록합니다. Java와 CUDA 등에 영향을
주는 환경 변수 값은 원문을 저장하지 않고 해시로 비교합니다. 새 기록은
`source.runtime_evidence`가 `recorded`입니다.

과거 `rpg3-*` 측정에는 당시의 파일 해시와 환경 변수 전체가 없습니다.
`legacy-log-and-file-dates`라고 표시한 결과는 당시 로그의 JVM과 GPU 버전,
파일 날짜를 확인한 뒤 현재 대조한 세 가지 실행 조합에서만 재사용합니다.
같은 경로에서 파일 내용이나 옵션이 바뀌면 이 기록도 사용하지 않습니다.
이전 기록으로는 당시의 모든 환경을 확정할 수 없습니다. 새 환경과 직접
비교할 때는 `--force`로 다시 측정하세요. 자바 파일을 읽을 권한이 없으면
계획 조회도 중단합니다.

공통 기록과 사전 검사 로그는 `실험자료/test-runner/results`에 보관합니다.
사전 검사는 관련 파일과 실행 환경, 지난 성공 로그가 같을 때만 건너뜁니다.
프로세스 확인용 `psutil`은 시스템 설치본을 먼저 쓰며, 없으면 공통 실행기의
`python-deps`에서 읽습니다. 단순 조회에는 이 패키지가 없어도 됩니다.
게임 없이 확인하려면 `python -X utf8 -B tools/chunk_profile/test_reuse.py`를 실행합니다.

## Preparing a new client

This runner copies the currently installed Prism client into a new workspace
fixture. It uses the installed TD JAR unchanged, all active mod JARs, the selected
resource/shader packs, and the source JVM heap/collector. It never launches the
source instance or writes to its saves. The direct launcher must match the
installed Minecraft and NeoForge versions; preparation checks that contract.

```powershell
python tools/chunk_profile/run.py prepare NAME --no-shaders
python tools/chunk_profile/run.py run NAME '--regions=-15,-64;1024,1024' --timeout 1800
python tools/chunk_profile/analyze.py build/chunk-profile/NAME
```

Add `--request-telemetry` only when investigating TD request shape. It passes
`-Dtd.inference.requestTelemetry=true` to the clone and records that opt-in in
`process.json`. The resulting phase analysis reports full/ground work totals,
origin totals, bounded examples and history completeness when the selected TD
JAR supports them. Older JARs remain compatible and report no telemetry section.

The diagnostic also snapshots outer TD cache key membership under the provider's
lock and traces actual Streams `NetworkTracer.build` calls (the audited 2.15.2
signature). Cache recency is advisory because concurrent hits update it outside
that lock; internal inference-window maps are deliberately not read unsafely.
Cache and trace snapshot overhead is recorded outside the phase timer. Trace
network summaries precede TD's return-time refinement; no native build in flight
does **not** prove that all Streams work is finished. The analyzer retains trace
availability, in-flight keys, and error/drop counters.

For the installed pack's Streams ablation, add `--without-streams` to `prepare`.
Preparation verifies the Streams JAR's declared mod ID and removes that single
artifact from the fresh clone. The manifest retains its source hash and verifies
the remaining mod count. The copied world's natural-river `enabled` byte becomes
zero while its version, seed and scale are preserved; the exact-Streams marker
is omitted. Both edits are required by TD's persisted-world adapter checks and
are recorded explicitly. The source instance and source world remain unchanged.
This control measures generation without Streams rivers; compare FP32/FP16
within the same ablation, with the same source inputs and region order.

For a controlled TD source comparison, prepare two different fixture names from
the same closed source instance. The baseline omits `--td-jar`; the candidate
copies only the supplied TD JAR over the cloned TD JAR, leaving the player
instance unchanged.

```powershell
python tools/chunk_profile/run.py prepare td-baseline --no-shaders
python tools/chunk_profile/run.py prepare td-candidate --no-shaders --td-jar 'C:\path\to\NeoForge-terrain-diffusion-mc-candidate.jar'
python tools/chunk_profile/run.py run td-baseline '--regions=-15,-64;1024,1024' --timeout 1800
python tools/chunk_profile/run.py run td-candidate '--regions=-15,-64;1024,1024' --timeout 1800
```

To compare the reviewed FP16 decoder against the installed FP32 default with the
same TD JAR, pass the candidate only while preparing the FP16 clone:

```powershell
python tools/chunk_profile/run.py prepare decoder-fp32 --no-shaders --decoder-precision fp32
python tools/chunk_profile/run.py prepare decoder-fp16 --no-shaders `
  --decoder-fp16 'C:\path\to\decoder_model_fp16.onnx'
```

`--decoder-fp16` accepts only the reviewed 56,077,790-byte model with SHA-256
`af32fdd6955f15611c5fe4696f5a6c96dd008657b361f391db1c948739d125ee`. It stages it
as `terrain-diffusion-models/decoder_model_fp16.onnx`, adds
`inference.decoder_precision=fp16` only to the clone configuration, and records
the source path, staged path, hash, size, and configuration selection in the
input manifest. `--decoder-precision fp32` forces the clone-only FP32 baseline.
With neither precision option, preparation preserves and records the installed
effective setting: an installed FP16 setting must have the same validated candidate
already present in the copied model directory. Before launch, the runner hashes every
staged input and again verifies the fixed FP16 model identity; a changed candidate or
configuration invalidates the fixture.

`--td-jar` accepts only a readable NeoForge JAR declaring
`terrain_diffusion_mc`. The fixture manifest retains both the installed source
JAR hash and selected replacement provenance/hash. A source JAR passed back as
an override, multiple active TD JARs, a changed fixture, or a reused fixture is
rejected. Compare manifests, diagnostic JAR hash, regions, shader setting,
seed, and terrain/structure fingerprints before comparing timing.

`prepare` selects the most recently saved world unless `--world NAME` is given.
It copies world generation metadata, world configuration and datapacks, removes
the copied player tag and clears `initialized` in the **copy**. It copies no
region, entity, POI, player, saved structure index or Streams graph data. TD
profile markers and structure placement settings are retained. Model/config
files are real, hash-verified copies. An existing destination is refused.
`--no-shaders` changes only the clone's Iris setting and records the override.
The example coordinates describe the October 27 seed, not universally suitable
land locations. Inspect the receipt's biomes and structures for each world.

The probe opens the copied world, waits for initial settling and then requires
the TD inference lane to be empty for three seconds. Each region requests 8x8
FULL chunks by default, with eight outstanding requests per batch. Tickets are
admitted/removed on the server thread; future requests originate off-thread.
Each later phase also waits for an idle inference boundary. The fixture must be
unrun, and the process holds the repository probe-suite lock. Keep other Java,
CUDA and game workloads out of the run.

Both process exit zero and a successful fresh receipt are required. Retain
`input-manifest.json`, `process.json`, `receipt.json`, `analysis.json`, logs,
GPU/process samples and the source-preservation result. A failure does not make
the generated fixture reusable: prepare a new destination. An interrupted parent
can leave its recorded Java PID running; inspect that task-owned process first.

### Fast Noise biome-palette regression

For the installed Fast Noise 1.0.13 compatibility patch, add
`--fastnoise-biome-audit` to `run`. It requires both the synthetic 1--64 biome
cardinality boundary audit and a per-chunk audit of every requested generated
chunk, including an observed client delivery of the selected target chunk. The
receipt must contain a passed root `fastnoiseBiomeAudit`, a passed
`fastnoiseClientDelivery`, and passed `fastnoiseBiomeAudit` maps for every phase
chunk; a normal successful chunk profile receipt is not enough for this check.

The strict runner additionally requires a generated section with more than eight
biomes. Habitat changes can remove that counterexample: the coherence fix reduced
the original target from ten to seven. Its final Minecraft process, all five FULL
chunks, 25 producer boundary cases and spatial receipt succeeded, but the launcher
correctly rejected that missing coverage condition. Retain that result as such;
do not label the strict launch a pass or invent a restart snapshot. The preceding
ten-biome fresh/reload test used byte-identical compiled palette-fix code. For
habitat-only comparisons use `--wetland-spatial-audit`; it has separate evidence
requirements and does not promise a naturally generated high-cardinality target.

After that successful run, use the same coordinates and flag with `restart` to
test the copied saved world without generating replacement chunks:

```powershell
python -B tools/chunk_profile/run.py restart zfastnoise-palette-fix-20261115 `
  --fastnoise-biome-audit --regions=372,-7 --side 1 --chunk-x 372 --chunk-z -7 `
  --settle 45 --timeout 1800 --phase-timeout 900
```

Restart refuses an altered mod set, a changed diagnostic JAR, an absent or
failed first receipt, a different target, and missing saved region entries. It
records immutable first-run evidence separately in `process.json`, `receipt.json`
and `launch-result.json`; restart evidence is written to `restart-*.json` and
`logs/restart-launcher.log`; it retains `pre-restart-latest.log` and
`pre-restart-debug.log` if present before Minecraft rotates them. The successful
first run records hashes of the clone-local configuration, model, copied-world
and mod trees in `restart-input-manifest.json`; restart verifies those hashes
before it launches.
This is a saved-chunk reload test, not an original-player-save test.

### Wetland spatial audit

Add `--wetland-spatial-audit` to a fresh `run` to export and verify the
clone-local `wetland-spatial.csv` evidence file. Before building or launching the
diagnostic, the runner automatically executes `tools/test_macro_context.py`
(including habitat continuity and rectangular/overlap fixtures) and the spatial
analyzer tests. A failure stops the launch and leaves `audit-preflight.json` and
its logs. Selecting `--fastnoise-biome-audit` also runs the version-gate check.
These are repository source checks; the selected runtime JAR still requires the
in-game audits, including actual palette cardinality and independent expected
samples. They do not certify a different JAR from source-test success alone.

After the game exits, the runner verifies the CSV hash, seed, named sites and
actual grid geometry: exactly four 256x256 windows at four-block spacing. It
automatically writes `wetland-analysis/summary.json` and maps (when Pillow is
available), and references the summary hash in `launch-result.json`. The report
includes connected area, isolated-cell fraction, neighboring wetness changes
and boundary weight changes. Missing/invalid measurements fail the run;
`qualityAcceptance: review_required` means distribution and visual quality still
need review. There is no universal biome-area pass threshold.

The same flag also records `wetlandPhysicalAudit` for each requested FULL chunk
before releasing its ticket: saved biome columns, surface-connected water and
depth, mud beds, lily pads, sugar cane, and logs at all heights. Interior water
neighbors are local geometry, not proof of pool containment or which feature
created the water; log counts can include structures. These block observations
are separate from the terrain-field CSV and from rendered scenery acceptance.
`wetlandPhysicalAuditSeconds` reports scan overhead within the phase's elapsed
time; this remains a correctness run, not an isolated performance benchmark.

```powershell
python -B tools/chunk_profile/run.py run wetland-spatial-20261115 `
  --wetland-spatial-audit --regions=372,-7 --side 1 --chunk-x 372 --chunk-z -7 `
  --wetland-sites='-2400,-2560;-1152,-2304;-1664,-1952;320,-1696' `
  --wetland-seed=-6488320557633928975 `
  --settle 45 --timeout 1800 --phase-timeout 900
```

This enables correctness mode in the diagnostic, so its timing is not an
isolated performance measurement. If a saved-chunk restart is also requested,
pass the same flag: the restart does not sample again, and instead requires the
first receipt and its retained CSV to validate. A failed first run remains
preserved evidence and cannot be reused; prepare a new fixture for another fresh
attempt.

For a paired comparison, use `--wetland-baseline <successful-fixture-directory>`
instead of manually copying coordinates. The runner inherits the four sites and
rejects mismatched seed, scale, loader versions, prepared files (mods, settings,
models and initial caches), ordered chunk requests or recorded launch settings
before building or launching. Only the TD JAR may differ. The baseline must have
`passed: true` in `launch-result.json`, intact CSV evidence, and recorded settle
settings; older runs without these fields are historical evidence, not accepted
baselines. Do not manufacture missing receipts. Prepare both fixtures from the
same inputs and use the same launch settings. This checks recorded conditions;
it does not establish bit-identical GPU output or rendered scenery.

For manually chosen sites, `--wetland-sites` accepts exactly four `x,z` pairs
separated by semicolons and requires `--wetland-seed` matching the prepared
world. Without either option, sites are discovered in the current world.
Sites/seed/baseline options require `--wetland-spatial-audit`. A restart reuses
the first evidence; do not pass `--wetland-baseline` again. If explicit sites
are supplied on restart, they must match the first-run process metadata.

## Interpret the measurements

- ONNX run counters measure host-observed calls, including synchronization, not
  GPU kernel time alone. Model counters separate base, coarse and decoder work.
- Executor and provider execution overlap ONNX calls. Queue waits overlap each
  other. Do not add these counters to elapsed time or call their sum a percentage.
- `ThreadMXBean` sampling attributes CPU deltas to sampled stacks, including
  native entry points. It is approximate and has overhead. Waiting-stack counts
  are separate thread samples, not elapsed seconds or CPU work. GPU telemetry
  includes rendering and any other applications using that GPU.
- The first FULL request can require a wide river/terrain region and generate
  neighboring chunks. Later requested chunks can then finish in a burst. Dividing
  requested chunks by elapsed time is not sustained world-generation throughput.
- Initial generation, earlier phases and background prefetch warm terrain and
  river caches even though every fixture begins chunk-empty. Inspect before/after
  active/queued counters and readiness evidence. The player stays near spawn;
  ordinary integrated-server and client rendering work continue during the probe.
- The TD-only three-second idle gate does not establish Streams quiescence.
  Instrumented FP32/FP16 woodland runs began with identical outer cache keys but
  an existing Streams native build still in progress. Both then started the same
  next plate during the phase, while FP16 recorded more completed tile work. Model-call
  increases alone therefore cannot establish extra required work or explain a
  latency regression. Inspect native build traces and the last required chunk
  dependency before making either claim.
- The October 27 shaders-on exploratory run had no idle gate. Its timings must
  not be treated as a matched comparison against the later shaders-off run.
- Each successful phase includes `terrainStructureFingerprint`, a SHA-256 digest
  of the requested chunks' center surface height, biome key, and valid structure
  start IDs. It detects a changed sampled terrain/structure outcome, but is not
  full block equivalence or a guarantee that adjacent generated chunks match.
- A `groundToFullUpgrade` or `bothCompletedOverlap` telemetry result does not by
  itself show duplicated neural inference: height-only work can validly precede
  climate/biome work. Likewise, `postEvictionRecompute` with zero newly computed
  windows is not evidence of neural recomputation. Treat history drops or an
  incomplete history as limits on example and origin attribution. The analyzer
  does not interpret post-eviction causal flags or examples, even when a receipt
  contains them.
- Telemetry overlap, same-kind-repeat and post-eviction categories are not
  disjoint. Do not sum them. The analyzer treats receipts without
  `schemaVersion` as v1 and suppresses v1 overlap, overlap examples and
  queued-ground-reuse values because those classifications were corrected in v2.
- `stage_window_telemetry` contains exact per-stage window-key counters when the
  TD artifact supplies them. `recomputedWindows` identifies successful exact-key
  diffusion-window recomputation. Do not sum stage counts or treat them as ONNX
  call counts: a model call can batch several windows, and some stages perform
  no ONNX call. Per-stage history drops make its retained history incomplete. A
  changed `historyGeneration` invalidates that stage's delta; the analyzer marks
  it incomplete rather than claiming repeated work.
- Surface heights include tree canopies and vegetation: independent unmodified
  full-pack runs can differ here while underlying ground elevation is identical.
  Investigate mismatches in saved block columns; do not silently call them terrain
  changes or dismiss them as harmless. Structure support validation separately
  compares unbound and sampling-bound native terrain plans exactly.

The diagnostic mod is compiled separately with the existing production-library
classpath; it is never added to the release TD JAR or the player's mods folder.

## 검사 파일 보관

Completed fixtures may have duplicate `mods`, `terrain-diffusion-models`,
`natives` and `resourcepacks` directories pruned. Their `cleanup-receipt.json`
records the removal and content-addressed TD/Streams/probe JAR archives under
`retained-artifacts`. Receipts, manifests, logs and generated worlds remain.
Prepare a new fixture for another run; a cleaned historical fixture is evidence,
not a reusable launch directory. Keep only the current experiment's runtime
copies and archive its results before pruning them.

TD JAR archives follow the repository's
[JAR backup retention policy](../../docs/build.md#jar-backup-retention). Older TD
archives may be removed by an explicit cleanup; archive paths in historical
receipts then describe the original archival event, not current availability.
Keep cleanup receipts, other mod archives and shared model restoration objects.
