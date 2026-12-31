# Full-modpack chunk generation diagnosis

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

## 독립 강의 변경 전후 촬영

`prepare`에 `--without-streams --td-surface-rivers --td-jar <JAR>`를 함께 주면
복사본에만 독립 강을 켭니다. v3부터 v9까지 각각 빈 강 캐시에서 시작합니다.
실행을 마치면 월드에 저장된 강 버전과 시드·배율이 준비한 값과 일치하는지 확인합니다.

새 자연 지형을 촬영할 때는 `prepare`에 `--realism-preview --world '새로운 세계 (5)'`를
추가합니다. 이 경우 NeoForge 21.1.268과 위의 Java 25를 쓰며, 꺼져 있는 Streams
pre218은 원본을 확인하고 복사에서 제외합니다. 새 복사본의 오버월드에만
`biome_profile=3`을 기록합니다. 원래 지형은 `--preview-profile 1`로 선택합니다.
`run`은 준비 기록과 실제 강 데이터의 지형 설정이 같은지 확인합니다. 다시 촬영할 때는 새 이름을 씁니다.
두 설정을 같은 구도로 찍으려면 [산악 지형 비교](../realism/compare/README.md)를 따릅니다.

일반 새 월드는 세계 유형을 **Terrain Diffusion**으로 고르면 별도 팩 없이 독립형 설정 6과 생태 설정 2를 씁니다.
이 월드를 같은 설정으로 촬영하려면 위의 준비 명령에 `--preview-profile 6`을 추가하고 `--world`로 해당 월드를 고릅니다.
저장된 바이옴 설정과 데이터팩을 유지하며, 첫 실행과 재접속이 끝날 때 보존 여부를 확인합니다.
이전 생태 설정과 비교 촬영할 때는 위의 자연 지형 준비 명령에
`--independent-biomes --independent-companion <독립형 구조물 JAR> --preview-profile 6 --habitat-revision 1`을
추가합니다. 이 비교에서 생태 설정 2를 적용하려면 `--habitat-revision 2`를 주고, 기본 규칙을 적용하려면 생태 설정을 생략합니다.
해당 시험을 지원하는 모드 파일이 필요합니다. 단일 바이옴 전시 월드는 제외합니다.

`playerPhotos` 계획에서 이전 사진과 같은 구도를 유지하려면 각 `explicitSites` 항목에
이전 항공 사진의 `camera` 값을 `fixedAerialCamera`로 넣습니다. X와 Z는 촬영 지점의
좌표에 각각 16.5를 더한 값이며 카메라는 지면과 수면 위에서 아래를 향해야 합니다.
이 값을 생략하면 현재 수심과 강바닥에 맞춰 높이와 각도를 정합니다.
사선 사진은 기존 `fixedCamera`로 지정합니다.

`playerPhotos` 계획에 `"motionClips": true`를 추가하면 처음 두 지점까지 사선 사진을 찍은 뒤
같은 구도로 게임 시간 4초(80틱)를 더 기록합니다. 원본 사진 두 장은 그대로 둡니다.
`receipt.json`의 각 지점에 있는 `motionClip`에서 원본 화면 경로와 경과 틱, 실제 경과 시간,
주변 물살 수신 내역을 확인할 수 있습니다. 입자가 화면에 그려지도록 요청한 횟수와
플레이어가 물살을 눈으로 확인한 결과는 따로 판단합니다.

## RPG 지형 계산과 메모리 보관 실험

원래 Prism 인스턴스와 플레이 월드는 그대로 둡니다. 아래 명령은 저장소 최상위에서
실행하며 게임을 열지 않습니다. **실측과 사용자 승인 전에는 설치하지 않습니다.**

```powershell
$td = 'neoforge/build/libs/NeoForge-terrain-diffusion-mc-2.3.0-cuda+1.21.1.jar'
python -X utf8 -B tools/build_rpg_compat.py --td $td
python -X utf8 -B tools/build_decoder_retention.py --td $td --check-only
python -X utf8 -B tools/build_decoder_retention.py --td $td
```

첫 빌드는 설치된 TD·Streams 3.0.0-pre218·RPG Terrain·Lane과 옆 저장소
`../mob-optimization`의 소스를 확인합니다. 검토한 TD 변경만 허용합니다.
두 보조 모드와 `compatibility.json`은 `build/rpg-compat/<TD 해시 앞 12자리>/`에
생깁니다. Lane에 포함된 기능은 별도 모드로 추가하지 않습니다.

최근 지형을 메모리에 우선 보관하는 실험은 TD `f2134d7be652`에 맞춘 두 보조 모드와
검증 기록이 필요합니다. `--check-only`는 자바 실행 없이 입력만 확인합니다.
마지막 명령은 세 JAR의 전체 해시와 실험용 원본을 대조하고
`build/decoder-retention/f2134d7be652/`에 실험 모드와 `validation.json`을 만듭니다.
파일이 다르면 중단하고 바뀐 코드와 호출부를 다시 검토합니다.

1. 별도 인스턴스 사본에서만 RPG Terrain과 Lane을 검증한 한 쌍으로 교체합니다.
   비교할 두 사본 중 하나에만 보관 실험 모드를 추가합니다. 시드·배율·유역·메모리
   한도·청크 순서를 맞추고 `prepare`에 `--td-jar $td --fresh-streams-3`를 붙여
   강 계획 없이 새로 준비합니다. `--terrain-addon`은 한 쌍을 교체할 수 없습니다.
2. 진단할 때는 양쪽 모두 `prepare`와 `run`에 `--request-telemetry`를 붙입니다.
   실행 전 `input-manifest.json`에서 실제 파일과 초기 상태를, 실행 후 로그에서
   최적화가 켜졌는지 확인합니다. 정상 종료와 저장, 원본 월드 보존을 확인한 뒤
   아래 예시의 두 폴더 이름을 실제 측정 이름으로 바꿔 읽습니다.

```powershell
python -X utf8 -B tools/chunk_profile/terrain_recompute.py build/chunk-profile/control build/chunk-profile/retention
```

구역별 변화는 `Phase`에서 비교합니다. 모델 한 번에 여러 구역을 처리하므로 모델 호출,
지형 재요청, 디코더 재계산 횟수를 서로 더하지 않습니다. `n/a`는 자료 없음,
`>=`는 기록 누락으로 확인 가능한 최솟값입니다. 재계산이 줄어도 실제 속도는
같은 조건에서 `--request-telemetry`를 뺀 별도 반복 측정으로 확인합니다.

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

## Verified October 27 findings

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
[`analysis.json`](../../build/chunk-profile/fullpack-oct27-shaders-off/analysis.json)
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

See [`comparison.json`](../../build/chunk-profile/optimization/comparison.json)
and its four linked run names for raw receipts and counters. The saved woodland
center columns have identical natural-ground elevations in both pairs. Canopy,
vegetation and some material placements vary even between unmodified runs, so
these results do not establish block-for-block world equivalence; see
[`saved-column-parity.json`](../../build/chunk-profile/optimization/saved-column-parity.json).

The separate full native density/support run
[`structure-binding-verified`](../../build/structure-density/structure-binding-verified/world/density-audit.json)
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
[`comparison.json`](../../build/chunk-profile/optimization-next/comparison.json).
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
[`decoder-comparison.json`](../../build/chunk-profile/optimization-next/decoder-comparison.json)
and the linked per-run receipts. Saved center ground elevations and biomes match;
some grass/rooted-dirt and vegetation placements vary even between repeated runs.

Final native integration `decoder-cache-final` passed with process exit 0 and a
fresh successful receipt: the same four structure starts and native locate
results, exact planning parity for the 82-piece adapted village, 3,343 CARVERS
columns and 109 FEATURES support columns. Release JAR inspection excluded probe
classes/resources. Artifact hashes and validation links are retained in
[`validation.json`](../../build/chunk-profile/optimization-next/validation.json).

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
[`validation-summary.json`](../../build/chunk-profile/streams-cache-fix-artifact/validation-summary.json).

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
[`summary.json`](../../build/chunk-profile/streams-batch-abba/summary.json).

Completed fixtures may have duplicate `mods`, `terrain-diffusion-models`,
`natives` and `resourcepacks` directories pruned. Their `cleanup-receipt.json`
records the removal and content-addressed TD/Streams/probe JAR archives under
`retained-artifacts`. Receipts, manifests, logs and generated worlds remain.
Prepare a new fixture for another run; a cleaned historical fixture is evidence,
not a reusable launch directory. Keep only the current experiment's runtime
copies and archive its results before pruning them.

TD JAR archives follow the repository's
[JAR backup retention policy](../../README.md#jar-backup-retention). Older TD
archives may be removed by an explicit cleanup; archive paths in historical
receipts then describe the original archival event, not current availability.
Keep cleanup receipts, other mod archives and shared model restoration objects.
