# Repeatable local validation

[처음으로](../README.md) · [빌드와 설치](build.md) · [사진 검토](build.md#player-photo-review)

| 확인할 내용 | 시작할 곳 |
| --- | --- |
| 구조물 거리, 마을, 기초, 지면 | [오프라인 검사 선택](#offline-checks) |
| 실제 생성과 저장, 위치 검색 | [검사 월드 준비](#fixtures-and-reproductions) → [서버 실행](#probe-execution-and-evidence) → [분포와 지지 상태](#density-measurements) |
| 바이옴 문제와 화면 비교 | [재현 절차](../tools/biome_iteration/README.md#biome-fix-iteration) · [사진 검토](build.md#player-photo-review) |
| 현재 내장 강 | [강폭, 수위, 강변 재질과 물살](../tools/orogeny/README.md#6판-강-검사) |
| 청크 생성과 화면 성능 | [청크](../tools/chunk_profile/README.md) · [FPS](../tools/fps_probe/README.md) · [그래픽 효과](../tools/photon_waving/README.md) |
| 메모리와 지형 계산 | [사용량 측정](../tools/memory_probe/README.md) · [설정 비교](../tools/optimization_bench/README.md) · [모델 계산](../tools/inference_bench/README.md) |
| 같은 조건으로 반복 | [이전 결과](#같은-조건의-측정을-다시-요청할-때) · [지형 재생](#terrain-replay) · [검사 파일 보관](#probe-input-storage) |

저장소 최상위 폴더에서 실행합니다. 원본 플레이 월드는 검사 대상으로 사용하지 않습니다.

## 같은 조건의 측정을 다시 요청할 때

공용 도구가 있는 PC에서는 `../실험자료/test-runner/README.md`를 참고해 오프라인 검사를 먼저 진행합니다.
저장소 최상위 폴더에서 `python -X utf8 -B ../실험자료/test-runner/run.py chunks server --offline-only`로
청크·서버·구조물 실행기의 동작을 함께 확인합니다.

청크·벤치마크·강과 구조물 서버 실행기에서 `--plan`은 읽기 전용 조회이고
`--offline-only`는 게임을 차단합니다. `--force`는 이전 결과를 무시합니다.
구조물의 `run_fast_tests.py`는 변경된 검사만 실행하고 이전 결과를 다시 검사할 때도
원래 보고서와 로그의 내용을 대조합니다. 재접속과 지형 기록·재생은 전용 절차를 유지합니다.

## Offline checks

When a change should preserve a result, identify the output that must match
(for example the chosen village and position, terrain height, biome, or snow
layers). Run the old and new production rules on the same inputs without
starting Minecraft. Include relevant boundaries, missing candidates and
fallbacks. For example, a simulation with predefined buildable sites can
verify which village wins. Checking how the modpack decides where it can build
requires evidence from that part of generation.

If the question concerns actual generated blocks, first compare existing
matched captures or saves at the same coordinates and generation stage.
Finish there when the evidence covers the requested outcome. If the missing
measurement needs live generation, use the smallest matching fixture and a
dedicated server when it supports the mods and measurement. If identical
settings can produce different results, repeat the same setting to measure
that variation before attributing a difference to the change. Use matched
client views for judgments about appearance, shaders, or other client behavior.

New Terrain Diffusion worlds record the selected FP16 or FP32 decoder and its
SHA-256 in `data/terrain_diffusion_decoder.txt`. The server checks this pair
before generating chunks. For an existing world without a marker, first verify
which decoder it used, select that model, then run `/td-decoder confirm` as an
operator to record it.

Run only the relevant independent checks, with one launcher owning their output
directories. For example:

```text
python tools/structure_placement/run_fast_tests.py --list
python tools/structure_placement/run_fast_tests.py --jobs 4 --only placement village component config
```

If a restricted Windows session rejects temporary-file creation or atomic moves,
use a dedicated writable directory under `build` for Java's `java.io.tmpdir`
or Python's `tempfile.tempdir`, then rerun the failed checks. A partial PASS
before an `AccessDeniedException` is not a successful suite.

The audited task list also includes `basic-villages` and `moss`. Each check runs in
an isolated output directory; logs and a new ordered `report.json` are
written under `build/structure-placement/fast-tests`. Default concurrency is four
(or fewer available processors), bounded at eight. Missing optional dependencies
are explicitly skipped in the default selection; an explicitly requested missing
check fails. Any executed check failure makes the launcher fail. `--jobs 1` provides
the same checks for a sequential baseline. The launcher lock does not cover manual
invocations of the underlying scripts.

Use these starting subsets with `--only`; inspect changed callers before omitting
other checks. A shared geometry/config change needs the union of affected rows.

| Changed area | Starting checks |
| --- | --- |
| Village distribution and group selection | `village config` |
| Structure spacing or component geometry | `placement component config` |
| 지면 높이 계산과 저장 | `height-cache structure-column` |
| 기초를 놓을 수 있는 높이 범위 | `structure-column foundation-support` |
| 경사와 지형 보정 범위 | `grade-bounds` (직접 선택할 때만 실행) |
| Natural floor support repair | `foundation-support placement component` |
| Template ground materials or monument depth | `structure-site` |
| Basic-village template/pool generation | `basic-villages component village` |
| Moss processor geometry | `moss` |
| 동굴 폐허와 데이터 읽기 | `lush-ruins lush-ruins-data` |
| 설치한 구조물의 바이옴과 위치 검색 | `instance-compat` |
| 지면 재질과 기초가 함께 바뀐 경우 | `structure-site foundation-support placement component` |

These are focused pure checks, not complete coverage of game integration. Changes
to generator/mixin ordering or native placement still need the relevant server
probe. River/ecology changes use their existing focused harnesses; they are not
covered by this structure-only task list.

For structure-generation stalls with `ImmutableCollections$SetN.probe` under
`PlacementGeometry.Occupied`, retain the defensive unmodifiable `HashSet` storage.
The voxel record hash clusters dense coordinates in JDK 21's `Set.copyOf` table;
copying a 32-cubed volume reproduced the expensive probing. Collision footprints
are cached by piece identity only within one generated start's pair scan (including
unknown/null footprints), and must be discarded before movement or another layout
attempt. Check `placement component` plus a fresh density/support probe; compare
accepted starts and input manifests before interpreting timings.

Basic-village asset generation checks the pinned source JAR, scans NBT tag
boundaries and rewrites only changed pool strings. It writes generated files
only when their bytes change. `--check` remains read-only. To reproduce the
checked-in gzip bytes, use the Windows Python 3.14.5 build with zlib-ng.
Python 3.13 with standard zlib can produce different compressed bytes for the
same NBT. Keep the byte-for-byte check and malformed-list tests in place.
Profile repeated parsing and avoidable writes before adding a persistent cache
whose invalidation would need to cover sources, tools and dependencies.

### 지면과 경사 검사

JDK 21이 설치된 폴더를 `JAVA_HOME`으로 지정합니다. 경사 검사에는 로컬 NeoForge 빌드가 필요합니다.
빌드한 클래스 파일에 따라 결과가 바뀔 수 있어 `grade-bounds`는 선택할 때마다 다시 실행합니다.
성능까지 측정할 때만 `python -B tools/structure_placement/run_grade_bounds_tests.py --benchmark`를 사용합니다.

```text
python -B tools/structure_placement/run_fast_tests.py --only structure-column grade-bounds
```

| 별도 검사가 필요한 경우 | 안내 |
| --- | --- |
| 조립 조각, 모드별 데이터 | [구조물 호환 검사](structures.md#모드-호환) |
| 지하 지형과 물길 | [지하 검사](geology.md#지하-생성-검사) |

## Fixtures and reproductions

Reproduce a reported mod interaction with the installed mod set, world settings
and cache policy before reducing the fixture. A clean sample without a reproduced
baseline or exercised repair is observation, not fix verification. A vanilla compile JAR cannot establish NeoForge injection compatibility. For apparent grids or texture regressions,
distinguish placement from rendering using saved coordinates, actual plant/support
blocks and generation order before replacing models.

Default to dedicated workspace fixtures. If the user requests same-instance
testing, use a separately named copied world inside that instance, never the
original player save. The density runner below requires its workspace layout.

Prepared density fixtures must be real directories directly under
`build/structure-density/<name>`, containing `server.properties`, `eula.txt`, the
required mods/config/models, and matching world metadata. No player-save paths,
symlinks or junctions are accepted. Use the [structure requirements](structures.md); the runner does not create worlds or infer missing settings.
Before reusing a historical fixture, compare its current mod files with its
successful input manifest. Preparation hashes files that still exist; it cannot
restore removed dependencies. An emptied mod directory can copy successfully but
fail world loading with a missing Terralith biome before the probe starts.

원본에 `archived-model-inputs.json`이 있으면 저장소 최상위에서 파일 안의 `restore_command`를 먼저 실행합니다.
복원 도구는 SHA-256을 확인하고 다른 내용의 파일은 덮어쓰지 않습니다. 확인이 끝나면 표시 파일을 지웁니다.
복원 계획, 스크립트와 `retained-models/`를 함께 보관하세요. 시간 비교 전에는 ONNX 계산 파일을 다시 만들었는지 확인합니다.
[현재 검사 파일 보관과 복원](#probe-input-storage)도 참고하세요.

### 내장 강으로 새 월드 만들기

현재 구조물 검사는 작업 폴더에 있는 검사 월드에서 시드와 지형 설정을
가져와 내장 강 생성 방식(Orogeny v6)으로 새로 시작합니다.
`--fresh-orogeny`는 복사본에서 초기화 상태를 되돌리고 플레이어 정보,
Streams 모드와 설정, 기존 강 데이터와 청크를 제외합니다.
서버 검사 결과 `density-audit.json`의 `orogeny`에서 실제 활성화와 버전을 확인합니다.

```text
python -B tools/structure_placement/prepare_fixture.py --source build/<source-fixture> --target build/structure-density/trial --fresh-orogeny --center 108,20 --radius 40
```

이전에 쓰던 강 설정까지 재현해야 하는 경우에만 [구버전 검사 절차](../tools/streams_probe/README.md#저장된-강-재현)를 참고하세요.

검사 월드의 `world/level.dat`와 활성화된 데이터 팩을 함께 준비하고 `level-name=world`로 설정합니다.
데이터 팩이 빠지면 구조물이 하나도 생성되지 않을 수 있습니다. 검사 준비 도구는 생성된 청크와 저장된 구조물 목록을 복사하지 않습니다.

Center/radius inherit the source controls, falling back to the probe defaults
of `0,0` and `96`. Optional order/support controls retain their source settings.
`input-manifest.json` records SHA-256 for every effective input file and whether
the river cache was copied. Both source and destination bytes are hashed: an
unchanged destination keeps its timestamp, and changed files use verified atomic
copies. No hardlinks are created. Repeating preparation is supported only before
the target is run; generated files, removed source inputs leaving stale target
files, links and overlapping paths cause refusal rather than deletion. Use a new
target name for another fresh-world experiment. A forced termination can leave a
temporary file that must be inspected before retrying; normal copy failures clean
up their temporary file. Hashing still reads input bytes, so reuse reduces writes,
not all preparation cost.

## Probe execution and evidence

```text
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --prefetch 8 build/structure-density/before build/structure-density/after
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --shore-audit --verify-support build/structure-density/trial
```

These runners serialize Gradle/CUDA launches under one repository lock. They pass
NeoForge (default 21.1.249), CUDA and offline arguments directly, stream logs to each
run's `launcher-output.txt`, and atomically publish `suite-status.json` in its build
family. A successful run needs process exit zero **and** a fresh successful density
JSON. Stale/malformed/missing receipts fail the suite.
Status is refreshed every 30 seconds; queued runs continue without interactive
polling. Windows children are launched without console windows. The lock coordinates
these runners, not direct Gradle commands or a child left by a forcibly killed
parent. Keep other builds and GPU probes out of an active suite.

Review diagnostic callers and emitted artifacts, including delegated changes:
measurements must occur after the claimed lifecycle phase and refreshed values
must reach the final receipt. Distinguish plans, initial snapshots and post-tick
physical blocks. CSV shape checks cannot establish these semantics or visual
acceptance. Inspect task-specific processes after interruption before retrying;
never stop unrelated Java/game processes or edit compiled sources during a run.

## Density measurements

설치 모드 전체를 비교할 때는 두 개의 새 클라이언트 검사 월드에서 같은 시드,
초기 강 데이터, 모드와 설정을 사용합니다. `tools/chunk_profile/run.py run`에
`--structure-census 64 --chunk-x 80 --chunk-z -8 --census-dimensions all`을
추가하면 각 차원에서 64×64청크를 조사합니다. 시작 청크를 모두 검사한 다음
구조물이 선택된 청크는 끝까지 생성합니다. 종료 후 저장된 시작 정보와
대조합니다. 사진을 함께 찍을 수 있습니다.

`tools/structure_placement/structure_census_report.py`에 전후 월드 폴더를
순서대로 넘깁니다. `--before-other`, `--after-other`에는 나머지 차원을
조사한 폴더를 지정합니다. 같은 월드에서 함께 검사한 경우 같은 폴더를
지정합니다. `--inventory`에는 설치된 모드의 구조물 목록, `--output`에는
결과 엑셀 파일 경로를 지정합니다.

차원과 구조물 ID, 시작 청크가 같으면 한 위치로 셉니다. 사전 조립과 실제
조립의 재시도는 별도 열에 표시합니다. 묶음 미선택과 밀도 제외는 후보에서
뺍니다. 실제 후보 간 경쟁, 예상 범위만으로 막힌 경우, 바이옴 불일치와
조립 거부를 구분합니다. 후보가 없는 구조물의 실패율은 빈칸으로 둡니다.
깎기와 메우기 한도 초과는 별개로 기록합니다. 이전 검사의 통합 사유는
그대로 유지합니다. `sessionDiagnostics`에는 준비 중 방문한 주변 청크도
들어가므로 지정한 범위의 최종 생성 수나 재시도 횟수로 쓰지 않습니다.

검사 원본의 `verify-biome-sites.txt`에 구조물 ID와 검사 중앙의 지표 바이옴에서
기대하는 결과를 한 줄씩 씁니다. 예를 들어 TD 사막이라면
`desert_ruins:big_desert_ruin allow`, `minecraft:village_snowy deny`처럼 씁니다.
`biomeSites`에는 원래 허용 여부, TD 허용 여부, 찾기 규칙 수와 같은 시드의
조립 결과가 남습니다. 실제 생성 수는 별도로 저장된 구조물에서 확인합니다.

The separate `tools/structure_placement/density.init.gradle` census enumerates every
native candidate owner in a fixed area, not just TD winners, and records actual starts
and pairwise gap checks in `world/density-audit.json`. Use fresh worlds with identical
seed, mods, area and configuration for a before/after comparison. Ensure the saved
world has structure generation enabled; changing server.properties alone does not
change an existing world's generation options. Optional `verify-support.txt` checks
an actual adapted assembly through CARVERS and FEATURES; `reverse-order.txt` reverses
the census order for deterministic-generation comparisons.
The server's bare TD preset defaults to legacy biomes; it does not reproduce a
client world created with the natural-biome compatibility preset. Match the saved
`biome_source` (`natural_biomes`, `terralith`), dimension type and saved scale before
testing density or shoreline materials. The census records these resolved flags in
`fixture`; `require-ecology-scale1.txt` fails early on the wrong natural-biome setup.
A legacy-biome census previously produced grove outposts where the play world used
ecology steppe, so its village ratio must not be used to calibrate that play world.
`repeat-native.txt` containing `structure_id,chunkX,chunkZ` compares native assembly
NBT and nearby terrain heights twice before and twice after the census in one server
lifetime. Cross-process layout differences alone do not identify a threading bug.

Density additionally supports `--shore-audit` and `--prefetch 1..32`; default prefetch
remains eight. Prefetch controls pending chunk requests, not a thread count. Receipts
record `availableProcessors`, `processCpuTimeDeltaSeconds`,
`averageUtilizedLogicalCores`, `percentAvailableLogicalCapacity` and `phaseSeconds`.
CPU time covers the whole server JVM, including native work, over the census window;
it excludes launcher/Gradle startup and is not a GPU utilization metric. Unsupported
CPU counters are JSON null. Average utilized cores are CPU seconds divided by wall
seconds, normalized against logical processors for the percentage.

The local host has 16 physical / 32 logical CPUs. Available processors and runnable
threads do not establish utilization; historical logs without CPU-time counters
cannot prove full utilization. GPU execution intentionally serializes.

`chunkCensusObserverSeconds` separates submission round trips, future waits,
ticket cleanup, direct chunk fetches and result scanning. These are elapsed times
observed by the diagnostic thread, including scheduling and blocking; they do not
isolate terrain CPU work or disk I/O. `chunkCensusInference` reports existing
executor counter deltas for tasks, cumulative queue time and execution time during
the census. Overlapping task waits must not be added to observer times or read as
GPU utilization. Serialization also has a separate phase timer.
Density batch tickets are admitted on the server thread, while future requests
use the public off-thread API from the audit worker.
`ServerChunkCache.getChunkFuture` managed-blocks on the server thread, so wrapping
the whole request loop in `server.submit` silently serializes the batch. Results
are consumed in the configured owner order and tickets are cleaned up in `finally`.

Census, native locate, saved-index and serialization checks already share one
server lifecycle. Add `--verify-support` to verify physical foundations, or
`--verify-well-support` to require a basic-village buried well as well. Explicit
checks fail when no eligible structure is verified. `--shore-audit` records shore
classifier samples on an eight-block lattice within the selected census bounds,
through the end of the combined checks. It requires fresh nonempty evidence;
an inland region without qualifying samples fails this requested check. These
samples compare classifier outputs and are not a full river-block or visual audit.
Combine these options when the same fixture/area serves the checks, rather than
launching one server per check. Separate seeds, settings and cold-cache comparisons
still need independent fixtures.

For zero-start village censuses, inspect the selected owner and rejection or
defeating rival before widening bounds or biome eligibility. Enable the existing
cache trace with `trace-village-choices.txt`. Isolate competing structures only
for support tests, and do not report those fixtures as production density evidence.
Preserve both fixed-area and land-coverage measurements and report sample counts
and censoring. Candidate spacing is not realized mean spacing; a 70% draw among
viable groups does not guarantee 70% accepted villages in each region.

The support probe also reports `support.heightCacheAudit`: in one JVM it alternates
uncached and shared native-height plans for an accepted village, with fresh local
material checks and both accepting and rejecting policies. It requires exact plan
and rejection equality, records native height calls and thread CPU time, and marks
timings contaminated when inference runs or its counters are unavailable. This is
a small synthetic comparison, not a full-pack chunk-throughput measurement.
Village preflight shares only immutable ocean-floor/world-surface height pairs
within one synchronous candidate-cell choice (at most 65,536 columns). Support
material verdicts remain local to each assembly and policy; actual generation
revalidates its plan. The cache must never cross worlds, choices or terrain settings.
Run `python tools/structure_placement/run_fast_tests.py --only height-cache` for its pure checks.
Prepare native fixtures from a complete source with populated model files to avoid
including model downloads in repeated test startup.

For comparisons, use identical source, mods, seed, resolved biome/scale settings,
area, owner order and initial cache contents, with independent fresh chunk data.
Copy mutable assets and caches rather than hardlinking them. Compare start IDs,
owners, bounds and piece counts along with time; thread-count changes must not
change results. Cold graph construction and warmed graph reuse are separate
benchmarks. `--daemon` is opt-in for repeated Gradle launches; it cannot remove
Minecraft startup costs. Reuse a populated Gradle user home and avoid routine
clean builds. Inspect the final release JAR for diagnostic classes/resources after
using an init script.

## Terrain replay

### 구조물 검사에서 AI 계산 재사용

`tools/structure_placement/run_suite.py`는 기본으로 AI가 출력한 숫자만
`build/structure-ai-cache/v1`에 저장한다. 다음 검사도 새 검사 월드를 준비해
같은 명령으로 실행한다. 구조물 모드를 추가해도 모델 원본과 최적화 파일,
실행 환경, 입력 이름·크기·값이 같으면 재사용한다. 시드와 좌표는 입력에
반영된다. 바이옴, 지형 보정, 구조물과 청크는 다시 계산한다.

저장된 값이 없거나 손상되면 해당 입력만 다시 계산한다. 저장 한도는 8 GiB다.
한도에 도달해도 기존 값은 계속 읽는다. CPU와 CUDA에서 사용하며,
별도 그래픽 처리용 DLL을 쓰는 디코더는 직접 계산한다.
`world/density-audit.json`의 `aiCache`에 재사용(`hits`), 새 계산 요청(`misses`),
저장(`writes`), 손상(`corrupt`), 사용 제외(`skipped`) 횟수가 남는다.
기존 월드나 지형 기록에서 AI 출력만 복구할 수는 없다.

지형·바이옴·강·AI 변경 확인과 최종 검증에는 `--full-terrain`을 붙인다.
이때 AI 저장소를 읽거나 쓰지 않는다. 아래 두 지형 기록 옵션도 AI 저장소와
분리된다.

### Complete terrain snapshots

For repeated **structure-only** iterations, record the terrain inputs once and
replay them in a separate fresh fixture:

```text
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --verify-support --record-terrain build/terrain-replay/structure-base build/structure-density/record
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --verify-support --replay-terrain build/terrain-replay/structure-base build/structure-density/replay
```

Prepare both fixtures from the same source with identical area and controls using
`prepare_fixture.py`. Each invocation accepts one fresh fixture. Recording must
finish successfully before a snapshot is sealed; existing snapshots are never
overwritten. Replay reruns native chunk/structure generation, locate, serialization
and requested support assertions, using recorded complete height/biome/ecology
tiles. Replay skips terrain inference and classification. `--shore-audit` refuses replay.

The manifest hashes actual fixture inputs, models, mods, production sources,
resources, build definitions and diagnostic hooks. Changes invalidate reuse,
including added/removed files. Only `world/structure/`,
`config/StructurePlacementConfig.java` and fixture
`config/terrain-diffusion-structures.json` are excluded to allow structure policy
iteration. Inspect those changes for new terrain dependencies. Missing, altered
or incompatible tiles fail the run; there is no live-inference fallback for a
missing recorded tile. Changes that request terrain outside the recorded region
require another recording. Runtime metrics disclose replay hits, misses, I/O time,
bypassed computations and residual ONNX work. Partial/raw terrain paths are not
intercepted, and nonlegacy sampling is unsupported. Snapshots are workspace test
artifacts, not saved chunks or reusable test verdicts.

The Python manifest and binary codec checks are also independent of Minecraft:

```text
python -m unittest tools.structure_placement.test_terrain_snapshot
python tools/structure_placement/run_terrain_replay_tests.py
```

## Launcher regression checks

The runner contracts and telemetry can be checked without starting Minecraft:

```text
python -m unittest tools.test_probe_suite tools.structure_placement.test_run_fast_tests
python -B -m unittest tools.test_probe_storage tools.test_probe_storage_integration tools.test_probe_storage_safety
python -m unittest tools.structure_placement.test_java_test_support
python -m unittest tools.structure_placement.test_prepare_fixture
python tools/structure_placement/run_density_telemetry_tests.py
```

## Probe input storage

청크 생성, FPS(Voxy·물리 모드 포함), Photon 검사는 게임이 종료되고 결과 확인이
끝나면 모델·모드·실행 라이브러리의 중복 사본을 자동으로 정리합니다. 내용이 같은
파일은 공용 폴더에 한 벌만 보관합니다. 검사 중에는 각 월드가 독립된 사본을 씁니다.
청크 검사를 재시작하면 필요한 파일을 원래 내용과 수정 시각으로 복구하고 종료 후
다시 정리합니다. 저장한 청크, 스크린샷, 검사 기록, 셰이더 설정, 분석용 모드는
실험 폴더에서 계속 볼 수 있습니다.

`build/<이름>-release/` 바로 아래에 같은 프로젝트를 복사해 배포 검사를 해도
복구 파일은 원본 프로젝트의 `build/probe-inputs/`에만 새로 저장합니다.
`archive`와 `restore`는 배포본에서 그대로 실행하세요. 공용 폴더에 파일이 없을
때만 배포본에 남은 사본을 SHA-256으로 확인해 복구합니다. 배포본을 옮길 때는
원본의 공용 폴더와 각 검사의 복구 기록도 함께 보관하세요.

`build/chunk-profile/` 직속 청크 검사에서는 `config/super_resolution/libraries/`와
`.sable/natives/` 직속의 DLL, `resourcepacks/`와 `shaderpacks/` 직속의 ZIP도
공용 저장소에 보관합니다. 검사 중 생성되어 입력 매니페스트에 없는 파일도 포함합니다.
하위 폴더나 다른 검사 유형에는 이 규칙을 적용하지 않습니다. 같은 도구로 이미
보관한 청크 검사도 `archive`를 다시 실행하면 기존 복구 기록을 유지하면서 이 파일을
추가로 정리합니다. 보관 표시가 있거나 과거 복구의 원본으로 참조된 검사는 보호합니다.
`restore`는 SHA-256으로 내용을 확인하며, 같은 경로에 다른 파일이 있으면 덮어쓰지
않고 복구 기록을 남깁니다.

디코더 입력 캡처와 CPU·CUDA 파이프라인 성능 검사도 기본 출력 폴더
(`build/inference-bench/`)에서 완료되면 모델 사본을 정리합니다. 다음 성능
검사는 보관된 캡처에서 필요한 모델과 초기 캐시만 새 검사 폴더로 복사합니다.
디코더 단독 검사가 직접 읽는 모델은 캡처 폴더에 남습니다.

강·마을 검사에서 실패한 작업은 종료 기록과 준비 파일을 확인한 뒤 공용 폴더와
내용이 같은 모델과 계산 파일만 자동 정리합니다. 성공 판정과 최근 성공 2개는
그대로 유지합니다. 실행 중이거나 보관 표시가 있는 검사, 별도로 지정한 외부 성능
측정 폴더는 건드리지 않습니다.

아직 실행하지 않은 강·마을 검사나 디코더 입력 캡처는 준비 직후에 바로 쓸 수 있게
둡니다. 당분간 쓰지 않을 때는 해당 폴더에만 `archive-idle`을 실행하세요.
이미 끝난 실패 검사와 연구용 `build/research-*/pipeline-snapshot`도 지원합니다.
연구 폴더의 측정 결과에 입력 기록과 표본 파일의 검증값이 있으면 두 파일이
일치할 때만 정리합니다. 직접 만든 분석 스크립트를 실행하기 전에는 스크립트가
참조하는 준비 폴더도 함께 복구하세요.
다시 실행하기 전에는 그 폴더의 `archived-model-inputs.json`에 적힌 명령으로
복구하세요. 예를 들어 다음 두 명령으로 정리하고 복구합니다.

```text
python -B tools/runtime_inputs.py archive-idle build/structure-density/trial
python -B tools/runtime_inputs.py restore build/structure-density/trial
```

프로젝트 안에 만든 FPS 비교용 원본은 월드와 설정을 그대로 보관하고 모델과
모드의 중복 사본을 정리합니다. 다음 FPS 검사 때 필요한 파일을 공용 폴더에서
새 검사 폴더로 자동 복사합니다. 원본에도 모든 파일을 두려면 원본을 만들 때
`snapshot --keep-inputs`를 사용합니다.
비교를 위해 사본이 계속 필요하면 실행할 때 `--keep-inputs`를 붙입니다.
비교가 끝나면 `unpin`으로 보관 표시를 풀고 정리합니다. 이미 끝난 검사는
`archive`로 정리하고 `restore`로 복구할 수 있습니다.

```text
python -B tools/runtime_inputs.py unpin build/chunk-profile/trial
python -B tools/runtime_inputs.py archive build/chunk-profile/trial
python -B tools/runtime_inputs.py restore build/chunk-profile/trial
```

예전 실험은 각 폴더의 `archived-model-inputs.json`에 적힌 명령으로 복구합니다.
`build/probe-inputs/`와 해당 복구 기록을 함께 보관하세요. 다음 수정에서도
모드·설정·초기 캐시가 일치하면 기존 비교용 원본이나 아직 실행하지 않은 준비
폴더를 재사용합니다. 일회성 검사도 마지막 비교가 끝나면 결과와 고유 입력을
남기고 임시 사본을 정리합니다.

강·마을 검사는 최근 성공 2개와 보관 표시한 기준 자료를 유지합니다.
보관 표시를 풀면 기존 보관 규칙을 즉시 적용합니다. 예전에 이미 모델을 보관한
서버 검사나 종료 기록이 있는 일회성 실패 검사는 해당 폴더에
`tools/runtime_inputs.py archive`를 실행해 남은 중복 파일도 정리할 수 있습니다.

Successful server suites automatically manage their model inputs.
After every job and its final checks succeed (including restart comparisons and
terrain snapshot sealing), the runner applies retention under the same exclusive
lock. It keeps the latest two eligible successful runs in each family and all
pinned runs. Older managed runs share SHA-256-addressed, independently copied
model objects under `build/probe-inputs/models/`; their duplicate model files and
matching regenerable ONNX caches are removed. Matching mod JARs and declared
ONNX cache graphs from the old run share verified restoration objects and are
copied back byte-for-byte on restore. Worlds, configuration, logs, screenshots
and diagnostic receipts stay in their original locations.

Only runs completed through the updated suite runners enter this policy; old
unmanaged fixtures are not swept. Failed suites do not advance the successful-run
window. The separate duplicate check above never registers failed jobs. Changed
inputs or evidence, explicit pins and protection lists in earlier cleanup plans
prevent archival. A storage or finalization error fails the suite and appears in
`suite-status.json`; a successful diagnostic alone does not mean retention passed.
This bounds successful model copies, not the total size of retained worlds, mods,
failed runs or deliberately pinned environments.

Pass `--keep-inputs` to a suite to pin its inputs, or manage a pin separately:

```text
python -B tools/probe_storage.py inventory
python -B tools/probe_storage.py pin build/structure-density/baseline
python -B tools/probe_storage.py unpin build/structure-density/baseline
python -B tools/probe_storage.py restore build/structure-density/trial
```

Inventory is read-only: inspect the largest consumers and distinguish original
inputs, regenerable caches and diagnostic evidence before choosing cleanup
targets. Logical file totals and unique hardlinked-file totals are not allocated
disk space. Restore copies verified model objects without hardlinks, refuses
conflicting destinations and removes `archived-model-inputs.json` only after all
models match. Launching or copying an archived fixture is blocked until then.
Older manual archives keep their own marker's restoration command. Keep the
shared model store and per-run storage metadata; do not remove archive markers
manually. Rebuild caches with the required policy before comparing timings.
