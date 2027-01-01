# 빌드와 설치

[처음으로](../README.md) · [검사](validation.md) · [플레이어 사진 검토](#player-photo-review)

명령은 저장소 최상위 폴더에서 실행합니다.

| 작업 | 위치 |
| --- | --- |
| 로컬 NeoForge 빌드 | [빌드 명령과 증빙](#builds-and-installation) |
| 화면 검토 | [플레이어 사진 검토](#player-photo-review) |
| 확인된 파일 설치와 복구 | [설치](#검증한-파일-설치) · [이전 버전 보관](#jar-backup-retention) |
| 배포 파일과 플랫폼별 작업 | [Gradle 명령](#build-task-layout) · [DirectML](#building-onnxruntime-with-directml) · [CUDA](../CUDA_INSTALL.md) |

## Builds and installation

For the local Windows NeoForge CUDA disk-library build, use
`python -B tools/build_neoforge.py`. It sets `JAVA_HOME` to the local JDK 21 and
`GRADLE_USER_HOME` to the repository `.gradle`, passes NeoForge `21.1.249` as one
argument, and shares the probe lock. Explicit `--java-home` and
`--gradle-user-home` overrides are supported; invalid paths and unsafe Windows
batch arguments stop before Gradle. Add `--check-only` to inspect the resolved
command and paths without building. The build rejects diagnostic classes/resources
in its output JAR. Installation remains a separate explicit step.

The probe suite now writes `validation-evidence.json` in each fixture automatically.
It binds a successful process and checked result to the production source contents
(including uncommitted files), prepared-input manifest hash, launch command and JDK
path. Production sources are frozen before preflight, and changes before launch
stop the child. Production sources or the manifest changing during a run make it fail. This
is provenance, not a claim that the fixture covers the complete installed modpack.

For an installable build, pass `--validation <fixture>/validation-evidence.json`
and `--biome-review <review-output>/player-review.json` to `tools/build_neoforge.py`,
repeating `--validation` for all reviewed required runs.
Stale source/result evidence stops before Gradle. After a successful build, the
tool checks again and writes `<mod.jar>.validation.json` beside the JAR, binding
its exact hash to those results. A build without this option is still available
for development, but has no validated-install permission.

## Player photo review

The player makes the visual release decision. For a focused change, photograph
one representative location per affected biome or setting. Show its aerial view
then its oblique view, one photograph at a time. Use the left and right keys or
the previous/next buttons. Add a boundary or detail shot if the question needs it.
Use matching cameras and light for before/after comparisons. Check animal spawn
rules with the server diagnostic. Request extra photos when needed.

Use the usual fixture and native schema-1 plan with `"playerPhotos": true`.
List only the desired locations in `explicitSites`. Both cameras are automatic;
an optional `fixedCamera` overrides the oblique view
(`x,y,z,yaw,pitch`; its block x/z must match the site). Set
`requiredBiomes` and use small whole-chunk windows around the locations. This
mode takes two photos at each listed location and skips the automatic survey.
Package the native capture with `tools/biome_review/bundle.py`. Existing native
bundles can also supply photos, using repeated `--image SITE:VIEW` options.

From the repository root in PowerShell:

```powershell
$env:PYTHONPATH = (Resolve-Path tools).Path + [IO.Path]::PathSeparator + $env:PYTHONPATH
python -B -m biome_review.player present BUNDLE.json build/player-photos
```

Show `photos.html` to the player. The gallery embeds full-resolution previews and
works offline. Only after the player explicitly accepts the photos, record their actual reply:

```powershell
python -B -m biome_review.player approve build/player-photos/photos.json --reply "PLAYER'S ACTUAL APPROVAL"
```

Supply the resulting `player-review.json` as `--biome-review` with the normal
server validation. Build and install verify the selected native photos, gallery,
source and exact JAR. A request for revisions leaves the candidate pending.

### 번역만 바뀐 경우

For a translation-only release, keep a separate copy of
the directly reviewed baseline JAR and its original review evidence. In place of
`--biome-review`, pass `--biome-review-baseline BASELINE_REVIEW.json` and
`--biome-review-baseline-jar BASELINE.jar` along with the candidate's normal
`--validation` evidence. Build and install both verify the original review and
compare JAR contents. A code, terrain, or other non-translation change still
needs a new review. The baseline JAR must remain available after the build;
do not point to the candidate's output filename. Other release checks still
apply. Keep the baseline copy with the review evidence, outside the live mods
and rotating backup directories.

## 검증한 파일 설치

Use `tools/memory_probe/disk_libraries.py RECEIPT LIBRARY MOD --install-mods DIR`
for local disk-library updates. Under the shared lock it checks the validation
sidecar, current sources, original result hashes and ONNX pairing before creating
destination files. Keep the original fixture evidence available until installation;
a rerun replacing that evidence invalidates the older build. Earlier runs have no
such receipts and are not retroactively certified. Manual file copies and the
separate initial memory-package migration are outside this update guard. Which
tests are required, runtime/modpack coverage, measurement semantics and visual
acceptance still require review; one successful probe does not prove all of them.

## JAR backup retention

Keep exactly one rollback version per installed Terrain Diffusion instance: the
distinct JAR that was installed immediately before the current JAR. Identify
versions by SHA-256 and verified installation history, not the filename, semantic
version or file modification time. Reinstalling identical bytes must not replace
the previous-version backup. A first installation has no previous version.

The disk-library installer maintains this backup under the instance's
`.terrain-diffusion-backups/td-jar/previous/`. Preserve the matching ONNX receipt
and any companion library needed to restore that version. Stage and verify the
outgoing version before installation; rotate the previous backup only after all
installed artifacts verify successfully. Failed installations must preserve
recovery inputs. Keep installation and cleanup receipts as evidence.
An interrupted update may leave `.staging-*` or `.retired-*` recovery directories;
the next update refuses to proceed until those inputs are reviewed and recovery
is completed. Do not delete them as routine old-version backups.

This is also the default policy for manual updates: do not accumulate additional
dated JAR backups in the workspace, instance or copied test templates. The
installer rotates only its own managed backup; legacy backup locations require
an explicit, reviewed inventory before cleanup. Current installed JARs in other
instances, active fixture inputs, unrelated mods/configuration, player worlds and
shared model restoration objects are outside JAR backup cleanup. Historical
archived TD JARs count as backups; pruning them can make exact historical reruns
unavailable, so record the removed paths and preserve the diagnostic receipts.

## Building from Source

An internet connection is required during the build to fetch the pinned model manifest metadata from Hugging Face.

The `-windows` build requires `libs/onnxruntime-dml.jar`, which is provided as part of the repo. See [Building onnxruntime with DirectML](#building-onnxruntime-with-directml) to build from source.

### Build task layout

Use `Windows` in commands when you want the DirectML build. The old `Dml` task names still work as aliases, but the readable names are preferred.

| What you want | Command |
|---------------|---------|
| Fabric + NeoForge, Windows/DirectML | `./gradlew buildWindows` |
| Fabric + NeoForge, CUDA | `./gradlew buildCuda` |
| Fabric + NeoForge, CPU/CoreML | `./gradlew buildCpu` |
| Every loader and every variant | `./gradlew buildRelease` |
| Every loader/variant, copied into `build/release/` | `./gradlew collectReleaseJars` |
| Fabric only, Windows/DirectML | `./gradlew buildFabricWindows` |
| Fabric only, CUDA | `./gradlew buildFabricCuda` |
| Fabric only, CPU/CoreML | `./gradlew buildFabricCpu` |
| Every Fabric variant | `./gradlew buildFabricAll` |
| NeoForge only, Windows/DirectML | `./gradlew buildNeoForgeWindows` |
| NeoForge only, CUDA | `./gradlew buildNeoForgeCuda` |
| NeoForge only, CPU/CoreML | `./gradlew buildNeoForgeCpu` |
| Every NeoForge variant | `./gradlew buildNeoForgeAll` |

Equivalent direct Gradle property calls still work:

```
./gradlew build -PuseDml=true
./gradlew build -PuseCuda=true
./gradlew build -PuseCpu=true
./gradlew :fabric:build -PuseDml=true
./gradlew :neoforge:build -PuseDml=true
```

Compatibility aliases kept for existing scripts:

```
./gradlew buildDml
./gradlew buildFabricDml
./gradlew buildNeoForgeDml
./gradlew buildAll
```

Final jars are written under each loader module:

```
fabric/build/libs/
neoforge/build/libs/
```

For release packaging, use `./gradlew collectReleaseJars`. It copies the distributable jars into:

```
build/release/fabric/
build/release/neoforge/
```

### Building onnxruntime with DirectML

**Requirements**

- [Windows 10 SDK (10.0.17134.0)](https://developer.microsoft.com/en-us/windows/downloads/sdk-archive/index-legacy) — for Windows 10 version 1803 or newer
- Visual Studio 2017 toolchain — install *Desktop development with C++* from the VS Installer
- Visual Studio 2022 toolchain — same as above
- Python 3.10+: [https://python.org/](https://python.org/)
- CMake 3.28 or higher

Keep both VS toolchains up to date. Full details at the [ONNX Runtime build docs](https://onnxruntime.ai/docs/build/inferencing.html) and the [DirectML EP requirements](https://onnxruntime.ai/docs/execution-providers/DirectML-ExecutionProvider.html#build).

**Steps**

Run all commands from the **Developer Command Prompt for VS 2022**.

```
git clone --recursive https://github.com/Microsoft/onnxruntime.git
cd onnxruntime
.\build.bat --config RelWithDebInfo --build_shared_lib --parallel --compile_no_warning_as_error --skip_submodule_sync --use_dml --build_java --build
```

The built jar appears in `java/build/`. Rename it to `onnxruntime-dml.jar` and place it in `libs/` in this repository.

### 생태계 압축 라이브러리

On Windows x64, the in-memory ecology cache uses the bundled Rust LZ4 codec.
Other platforms and failed native loads use DEFLATE. Add
`-Dtd.ecology.disableRust=true` to use DEFLATE for one launch.
To rebuild the Windows library, run `cargo build --locked --release
--manifest-path common/src/main/native/ecology/Cargo.toml --target-dir build/ecology-native`
on Windows x64 and copy `build/ecology-native/release/td_ecology_trial.dll` to
`common/src/main/resources/native/windows-x86_64/td_ecology.dll` before the normal mod build.

## Native runtime startup failures

If world creation reports `Terrain-diffusion models did not load`, inspect the
first `Failed to load terrain-diffusion models` entry in `logs/latest.log`.
An `UnsatisfiedLinkError` for `onnxruntime.dll` happens before model inference;
changing biome packs or `inference.device` cannot fix that native library load.
Failed model loading is retained for the process lifetime to preserve the original
cause and prevent repeated background retries. Restart Minecraft after fixing it.

The Windows build uses the local DirectML runtime, while the CUDA build uses
ONNX Runtime GPU 1.20.0. On NVIDIA systems with CUDA 12.x and cuDNN 9.x on `PATH`,
build `./gradlew :neoforge:build -PuseCuda=true` and replace the Windows mod JAR
with the CUDA JAR. Keep only one Terrain Diffusion mod JAR installed. See the
[CUDA runtime requirements](https://onnxruntime.ai/docs/execution-providers/CUDA-ExecutionProvider.html#requirements).
The CPU build (`-PuseCpu=true`) is also available for diagnosis.

Before launching Minecraft, test the exact runtime JAR with Java 21:

```text
java -cp "path/to/onnxruntime_gpu-1.20.0.jar" tools/onnx/RuntimeSmokeTest.java CUDA
```

Use `CPU` or `DML` with the corresponding runtime JAR. This checks native loading,
session creation and a small addition inference; it does not validate full terrain
models, world generation, or in-game performance.

### 메모리와 종료 동작

World shutdown closes terrain requests after saving, discards queued calculations,
and waits for running ONNX inference to finish. Late Streams requests remain bound
to the world that created them. Client exit also drains preview work and model
loading before JVM teardown; dedicated-server stop waits for model loading too.
Quitting can therefore briefly wait for an in-progress calculation instead of
interrupting native inference. Streams may log cancellation warnings for background
prefetch abandoned during shutdown.

For GPUs with sufficient free VRAM, `inference.offload_models=false` keeps models
resident during active inference and avoids repeated ONNX session creation. After
five minutes without GPU inference, both resident sessions and the shared offload
slot are released (checked once per second). The next inference reloads the needed
model; cached chunks do not trigger a reload. Resident models reload from disk to
avoid retaining a second copy of their weights in Java heap. The first generation
after idle therefore includes session startup latency. Inference and idle cleanup
share a lock so an in-flight inference cannot be evicted.
The default remains `true` for
memory-constrained clients. Measure with the actual shader pack before assuming server
probe VRAM usage represents client usage.

### 지표 높이와 모델 계산

New worlds save `fast_ground_sampling=true` in
`data/terrain_diffusion_world_settings.dat`. Height-only requests can then skip
biome/ecology classification and decode just the required elevation support. The
original full reference bounds still determine interpolation. Ground-only tiles
have a separate cache and never satisfy a request for biome or ecology data.
Existing settings without this field retain the complete classified-tile path;
the saved choice is reused when reopening a world. This avoids changing the
inference request order in existing saves. Decoder inference remains scalar.

Biome queries reuse complete classified tiles by default. An experimental 16x16
sampling path (`-Dtd.inference.legacySampling=false`) preserves numeric results but
can repeatedly reconstruct large reference planes when Streams interleaves regions;
it is unsuitable as the production default. Foreground requests can overtake queued
background sampling without crossing world-state barriers, and background work
retains bounded fairness.

Model window overlap-add decodes coordinates once per contiguous row instead of
once per float. It preserves row-major addition order, including overlapping
source/destination arrays. `python tools/test_float_tensor.py` compares the
production implementation with scalar coordinate enumeration across offsets,
empty regions, dimensions and aliases. Add `--benchmark` for the isolated tensor
operation; those times are not chunk-generation times. Compare native cold runs
separately, preserving the same fixture inputs and requested checks.

### Incendium

On the audited Incendium 5.4.x function bodies, TD defers origin helper initialization
until its chunk is ready, keeping server ticks responsive during generation. The helper
and persistent origin ticket are still created once; dependent helper features become
available after this brief initialization. Unknown function bodies retain vanilla
execution. `-Dtd.incendium.deferOrigin=false` disables this compatibility behavior.

[Incendium 원점 실험과 측정 범위](../tools/orogeny/incendium/README.md)를 함께 참고하세요.
