# Terrain Diffusion Mod [[Modrinth]](https://modrinth.com/mod/terrain-diffusion)

#### UPDATE: The research behind this mod has been accepted to SIGGRAPH 2026, the world's premier graphics conference! That means the research was officially peer reviewed and recognized as a significant contribution to the field. Enjoy the mod!

This is a Minecraft multiplateform mod integrating [Terrain Diffusion](https://github.com/xandergos/terrain-diffusion).

## Which version should I use?

Three builds are available on the [Releases](https://github.com/xandergos/terrain-diffusion-mc/releases) page:

**The CPU build is slow unless you are on MacOS.**

| Build                     | Supports                    | Setup required                          |
|---------------------------| --------------------------- | --------------------------------------- |
| **Windows** (recommended) | Windows with any modern GPU | None                                    |
| **CUDA**                  | NVIDIA GPUs                 | [CUDA + cuDNN install](CUDA_INSTALL.md) |
| **CPU**                   | Everything else             | None                                    |

> **Mac users:** the CPU build automatically uses CoreML for hardware acceleration on Apple Silicon. No extra setup is needed.

Use the `-cuda` build only if you are on Linux, or have an NVIDIA GPU and prefer CUDA (may improve performance).

## Requirements

- Windows with a GPU OR Linux with an NVIDIA GPU is strongly recommended. CPU inference works but is very slow.
- VRAM (GPU RAM) needed: 1.5GB
- RAM needed: 2.5GB (May need to increase Minecraft's RAM allocation)

One of the following:
- Minecraft with [Fabric](https://fabricmc.net/) and the [Fabric API Mod](https://modrinth.com/mod/fabric-api) installed
- Minecraft with [NeoForge](https://neoforged.net/) installed

## Usage

**If using CUDA build:** First see [CUDA_INSTALL.md](CUDA_INSTALL.md).

1. Download the mod jar from [Releases](https://github.com/xandergos/terrain-diffusion-mc/releases) for your Minecraft version and place it in your Minecraft `mods/` folder. Make sure the Minecraft version matches.
2. Launch Minecraft, at least once online to download the models (~2.5GB).
3. Create a world, and select the **Terrain Diffusion** world type. Click **Customize** to set the `World Scale` (see [Per-world settings](#per-world-settings) below).
4. The mod will search for a land spawn point near the world origin automatically. If the area around (0, 0) is entirely ocean, it may take a moment to find land. Use `/td-explore` (see below) to scout the world further.

## Exploring the World

The mod includes a built-in terrain explorer web UI. Run the `/td-explore` command in-game; it will print a clickable link (e.g. `http://localhost:19801`) that opens an interactive map in your browser. Click the map on the left to open a "detailed view". Click the detailed view to get coordinates in the bottom left. You can also filter for certain climates.

Use the explorer to scout continents, mountains, islands, and other interesting terrain before venturing out in Minecraft.

상세 지도에서 `바이옴`을 켜면 현재 월드의 지표를 최대 128블록 폭으로 확대한다.
색은 예상 바이옴이고 선은 4블록 간격으로 확인한 경계다. 마우스를 잠시 올려 두면
좌표와 바이옴 ID가 뜬다. 생성된 청크가 있으면 해당 청크의 지표 높이와 바이옴을
함께 표시한다. 기본은 꺼져 있으며, 현재 월드의 시드에서만 쓸 수 있다.

The seed box accepts signed Minecraft seeds and unsigned 64-bit decimal seeds.
Changing or randomizing the preview seed keeps the running world's seed and terrain cache intact.

### Regional biomes, rivers and conditioning maps

Terrain Diffusion applies regional selection to newly generated terrain in existing
and new TD worlds. Eligible temperate forest, meadow and rainforest regions can
select seasonal forest, lavender field or redwood forest when Biomes O’ Plenty
provides those entries. Regions Unexplored can supply maple forest. The
`terrain-diffusion-mc:regional_overlay` biome tag controls the optional entries.
The surface pass consults the installed mod's registered floor rule in those
biomes. TD’s climate, soil and vegetation features run in their usual generation
stages. Showcase presets retain their designated biome.

The `terrain-diffusion-mc:scale_spacing` structure-set tag includes vanilla
igloos and swamp huts. TD multiplies the vanilla spacing and separation by
`sqrt(world scale / 2)`, rounding to whole chunks. The first load with this
feature records the spacing scale in the world's TD settings. This keeps the
structure grid stable through later terrain-scale changes. Only exact native
random-spread placements qualify. A datapack can replace the tag to choose the
eligible sets.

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

To supply a local coarse conditioning map, prepare a CSV in row-major order
with increasing eastward X and southward Z. Coordinates are integer coarse
model lattice coordinates. For the standard model one cell spans 256 native
model pixels multiplied by the world's scale in blocks. The header is

```csv
x,z,elevation_m,temperature_c,temperature_seasonality_c_x100,annual_precipitation_mm,precipitation_cv_pct
```

Use metres relative to sea level, mean annual temperature at local elevation in
degrees Celsius, the standard deviation of monthly temperature multiplied by 100,
annual precipitation in millimetres, and monthly precipitation coefficient of
variation in percent. Supply the elevation in metres, including negative depths.
The reader interpolates the physical input and converts elevation to the signed
square root used by the model. For a 64 × 48 raster starting at (-32, -24), run

```sh
python -B tools/inference_bench/make_conditioning_map.py my-map.csv terrain-diffusion-models/conditioning/42.tdcm --seed 42 --origin -32 -24 --size 64 48
```

The output belongs under the Minecraft instance's model directory. The default
edge blend is one raster interval. `--feather 0` keeps every supplied boundary
value exactly. Beyond the raster TD uses its procedural conditioning map.
The SHA-256 of the complete file identifies the input for terrain caches.
Start the world with the intended file in place.

## Configuration

Edit `config/terrain-diffusion-mc.properties` (created automatically on first launch):

```
# Terrain Diffusion MC configuration

# Inference device: "cpu", "gpu", or "auto" (try GPU first then fall back to CPU).
# "gpu" uses DirectML on the -windows build, or CUDA on the -cuda build.
# GPU builds default to "gpu" so startup fails loudly if no GPU is detected.
# CPU build defaults to "auto": uses CoreML on macOS, otherwise CPU.
inference.device=gpu

# Offload inactive models from VRAM between pipeline stages.
# Keeps peak VRAM to ~1.5-2 GB. Set to false if you have ~2.5+ GB free for slightly
# faster generation.
inference.offload_models=true

# Validate SHA-256 for pre-existing files in .minecraft/terrain-diffusion-models.
# Set to false if you want to provide custom models/config files without hash checks.
validate_model=true

# Port for the local terrain explorer web UI (/td-explore).
explorer.port=19801

# Spawn search: coarse-pixel region sizes for finding a land spawn near (0, 0).
# Starts at initial_size x initial_size and expands by 8 each step up to max_size x max_size.
# Each coarse pixel covers a large area (hundreds of blocks), so 16–128 is typically sufficient.
spawn_search.initial_size=16
spawn_search.max_size=128
```

### Per-world settings

After a Terrain Diffusion update, existing and newly created TD worlds use the
updated terrain rules when Minecraft generates new chunks. Each world keeps
its saved scale and biome preset. Previously generated chunks retain their
saved terrain and buildings. Once loaded, these chunks still receive ordinary
block updates such as falling gravel and flowing water. Where exploration
crosses the old generation boundary, a change in slope, vegetation or coastline
can be visible.

Existing worlds with natural rivers also require a Streams adapter that supports
their saved river profile. For example, an enabled V8 save opens with its older
adapter. The Streams 2.17.3 adapter in the current pack expects V14.
Use a **new world** for [Streams 3.0.0-pre218](compat/streams/README.md).
Keep the original mod combination for worlds with TD's 2.x river markers.

Test worlds can enable individual terrain experiments with JVM properties. Each
property below defaults to false.

| JVM property | What it enables |
| --- | --- |
| `-Dtd.worldgen.experimentalRegionalRelief=true` | Seeded slope detail and regional relief on mountain faces. |
| `-Dtd.worldgen.experimentalMountainCavities=true` | Large roofed cavities and passages under mountain slopes. |
| `-Dtd.worldgen.experimentalCaveRegions=true` | World-seeded locations and variants of Terralith cave biomes. |
| `-Dtd.worldgen.experimentalRainShadow=true` | Drier ecological climate downwind of high ridges. |
| `-Dtd.worldgen.experimentalCliffStrata=true` | Sedimentary bands on exposed dry cliffs. |
| `-Dtd.worldgen.experimentalTalus=true` | Supported gravel or andesite below steep rock faces. |
| `-Dtd.worldgen.experimentalOceanRelief=true` | Ridges and trenches on the deep modelled ocean floor. |
| `-Dtd.worldgen.experimentalMarineCaves=true` | Coastal arches and blind caves in suitable rock at sea level. |
| `-Dtd.worldgen.experimentalRiverbedGuard=true` | Protection during carving for the bed and the five blocks below it in worlds using the finite river preview. |
| `-Dtd.worldgen.experimentalValleyWidth=true` | Narrows planned Streams channels where nearby valley walls constrain both banks. |
| `-Dtd.worldgen.experimentalValleyDepth=true` | Enables valley width adjustment and lowers the planned central bed by one block in eligible reaches. |

For Terrain Diffusion worlds, click **Customize** in world creation and set:

- `World Scale` (integer `1..6`)

This value is saved with the world save and affects:

- how many real-world meters each block represents (`scale=1` => `30m/block`, `scale=2` => `15m/block`, etc.)
- world max height for newly created worlds (assumes tallest point is 10000 real-world meters)
- 2 is recommended for a good balance of scale and playability. Use 1 for smaller, more compressed worlds.
- Lower values put more stress on the GPU (Terrain Diffusion runs more often), while higher values put more stress on the CPU (larger world height). Most modern GPUs will be bottlenecked by the CPU around scale 2 or 3.

## Common Issues

**A dynamic link library (DLL) initialization routine failed**

This can happen for some older Java versions. Please update to the most recent version of Java 21 or higher. The [latest Microsoft OpenJDK 21](https://learn.microsoft.com/en-us/java/openjdk/download) version is known to work.

**LoadLibrary failed with error 126** *(CUDA build only)*

This is typically due to an improper CUDA or cuDNN installation. See [CUDA_INSTALL.md](CUDA_INSTALL.md) for troubleshooting steps.

**java.lang.IllegalStateException: Failed to load terrain-diffusion models**

This typically indicates an "out of memory" error (the logs should show this as well).
Terrain Diffusion's models take up about 2.5GB of RAM, so make sure to allocate enough RAM to account for this.

**If your issue is still not resolved, please [raise it here](https://github.com/xandergos/terrain-diffusion-mc/issues/new).**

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

### Native runtime startup failures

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

### Structure search during world creation

Before spawn chunks are prepared, Minecraft computes concentric structure rings.
The vanilla preferred-biome search samples a 57-by-57 quart grid per stronghold
candidate. With Terrain Diffusion, repeatedly querying these points can fetch
large terrain tiles and contend with concurrent searches for the shared cache.

Terrain Diffusion skips only this ring-relocation call, returning no preferred
biome so Minecraft retains the original ring position. It submits no coarse or
exact terrain work for relocation. Merely bounding each search to a few tiles was
insufficient: many distant structure candidates still required minutes of AI work.

Lithostitched 1.8.1 wraps the source in `InjectorBiomeSource`. The ring-only policy
also checks its public `rootDelegate()` accessor: a wrapped Terrain Diffusion
source skips relocation, while wrapped ordinary sources retain normal searches.
Do not replace the wrapper for biome generation or use a global world flag here.
An unavailable accessor falls back to normal relocation with a warning. Skipping
relocation can change structure positions or biome-valid candidate counts; it does
not bypass the subsequent structure biome-validity checks.

Actual terrain, surface and cave biome generation remain unchanged. A structure's
separate biome-validity rules still apply. Other worlds retain their normal ring
search. Ordinary biome searches, including `/locate biome`, remain available and
can still be expensive because they query AI terrain on demand.

The upstream Terrain Diffusion source disables both horizontal and 3D biome search
globally. Do not restore those global null-return overrides just to fix startup;
the narrow ring callsite avoids also disabling player-requested biome searches.
The experimental coarse-ranked helpers remain unused by ring placement.

Run `python tools/test_ring_relocation.py --java-home "path/to/jdk-21"` to check
that the actual redirect submits no terrain work for Terrain Diffusion and forwards
other biome sources unchanged. This model-free test uses engine API stubs; build
against Minecraft and verify a fresh world for actual loader and timing behavior.

## Note For Mod Developers

While modifying the AI terrain itself is quite complex, the integration with Minecraft biomes is extremely simple. The model outputs elevation + 4 climate variables, and this is converted to Minecraft biomes with hand-written rules. This is the most immediate way to improve the quality of the terrain and is relatively easy, but takes time to get realistic. The entire biome classifier is [only 250 lines](https://github.com/xandergos/terrain-diffusion-mc/blob/master/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline/BiomeClassifier.java).

The terrain diversity far outpaces the biome diversity and there's a real opportunity to close that gap. I'm hoping someone goes crazy with it.

## River generation modes (1.21.1)

Normal worlds use the separately installed **Streams Reflowing** mod for its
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
[Streams integration setup and validation](tools/streams_probe/README.md).
The Streams mod is installed separately.

Streams **3.0.0-pre218** on NeoForge 1.21.1 reads TD terrain itself. Its
optional [river settings pack](compat/streams/README.md) favors longer main
channels and thinner tributaries. For a new world set an existing explicit
`minStreamLength` override to 576 to match the pack. The branch threshold is
112 blocks. These settings prune short routes and reduce sensitivity to slope
and climate. They do not extend a particular stream or cap width growth.
TD supplies biome groups for hydraulic
banks. The 2.x routing and carving hooks stay off.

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

In natural TD overworlds, tree ground decoration preserves existing ground under
water. Terralith's grass-producing `AlterGroundDecorator` can otherwise repaint
Streams' completed mud bed as grass. The guard is limited to that decorator's
ground write; dry ground decoration, trees, water and channel geometry retain
their existing handling. This affects new generation, not already saved chunks.

Towns and Towers' `village_beach` generates at `FLUID_SPRINGS`, so the automatic
surface-structure filter does not select it. Set its per-structure `surfaceMode`
to `SURFACE` to use the existing bounded, rounded terrain adaptation in fresh
starts. This does not change village distribution.

New TD worlds with Streams **2.16.2** use natural river profile **V13**.
It retains V11's gentle bends in narrow straight runs of at least 32 blocks, with at most four
blocks of lateral movement. Junctions, source/outlet endpoints and water grades
remain pinned; terrain, lake and watershed-border checks can leave a run unchanged.
Zero-width native source records remain pinned too; they delimit the following
usable run rather than preventing that entire downstream branch from being bent.
Other audited Streams versions still create V10 worlds. Saved V1–V12 worlds retain
their existing geometry and cache namespace, including newly generated chunks.
V11–V13 worlds require the 2.16.2 adapter and must not be downgraded to older adapters.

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
Terralith 2.6.2 omits `deep_warm_ocean` from its Overworld tag, so a conditional
NeoForge modifier attaches Terrain Slabs 3.1.2's existing feature to that biome.
Use the separate `terrain_slabs_ocean` placed feature with constant count 1:
sharing the native placement creates a `Feature order cycle found` error with
Apotheosis 8.9.0: its six dungeon features follow native slabs in TD boreal forest
but precede the extra ocean slab pass. Minimal fixtures without Apotheosis miss it.
An ID-only alias is insufficient because Minecraft compares placed-feature values.
The native `--terrain-slab-audit` Streams suite checks controlled contours and
actual loaded biome features, requires the old cycle to reproduce when Apotheosis
is loaded, checks the modified biome graph and generates a fresh FULL chunk.
It also requires exactly one slab pass in all ten loaded ocean biomes.
It does not establish visual acceptance.

Landmarks 1.2.0's nine placed features use conditional NeoForge overrides with
rarity-filter denominators multiplied by three. Expected placement attempts are
one third of their original frequency, with other placement filters preserved.
The same native audit checks all nine loaded values and optional-mod absence.
These fixes affect new chunks; they do not rewrite existing saved blocks. Use the
river planner regressions and the native `RiverScreenshotAudit` to check lake
selectors, final source-water heights and actual Terrain Slabs admission/placement.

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

World shutdown closes terrain requests after saving, discards queued calculations,
and waits for running ONNX inference to finish. Late Streams requests remain bound
to the world that created them. Client exit also drains preview work and model
loading before JVM teardown; dedicated-server stop waits for model loading too.
Quitting can therefore briefly wait for an in-progress calculation instead of
interrupting native inference. Streams may log cancellation warnings for background
prefetch abandoned during shutdown.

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

On the audited Incendium 5.4.x function bodies, TD defers origin helper initialization
until its chunk is ready, keeping server ticks responsive during generation. The helper
and persistent origin ticket are still created once; dependent helper features become
available after this brief initialization. Unknown function bodies retain vanilla
execution. `-Dtd.incendium.deferOrigin=false` disables this compatibility behavior.

For [experimental TD surface rivers](tools/river_planner/surface/README.md),
start a new TD Overworld without Streams or the older river modes and set
`-Dtd.rivers.surface=true`. Structures can stay enabled. The v9 planner
follows exploration, sharing elevation and runoff across adjacent regions.
Structure starts can consult the river plan before terrain blocks exist.
The planner checks narrow downhill passages between sampling points and
staggers drops across rocky channels. V9 varies bank slopes and blends the
mouth into the sea using the shape of the coast and the width of the river.
Existing v3 through v8 worlds keep their saved river rules in unexplored areas.
Channels use vanilla water and saved server currents. The feature is off
by default. Existing v1/v2 worlds and new worlds with explicit river bounds
keep finite planning and require structures disabled.

The older experimental [finite river preview](tools/river_planner/README.md) is a separate
Terrain Diffusion river planner and carver. It requires Streams river/lake
generation and world structures disabled. It uses Minecraft water and does not
port Streams' custom flowing-water system. Its persisted terrain cache belongs
to the preview world and must accompany any copy of that world.

## Lush Cave Ruins compatibility (1.21.1)

With Lush Cave Ruins installed, TD also admits `keeb_struc_lush:keeb_struc_lush`
in `terralith:cave/underground_jungle`. This is world-local eligibility: ordinary
worlds retain the mod's original `minecraft:lush_caves` predicate. The native
random-spread algorithm, trial-chamber exclusion, projected depth and jigsaw
layout remain; the surface reservation planner does not reshape this
underground structure. New generation and `/locate structure` use the same
placement. Existing chunks are not regenerated.

The exact `keeb_struc_lush:lush_ruins` set now uses at least 63 chunks of
random-spread separation. For installed 1.3-LTS this changes spacing/separation
from 14/8 to 69/63, preserving its six-chunk jitter, salt and exclusion zone.
Adjacent candidate origins are at least `(63 + 1) * 16 = 1,024` horizontal
blocks apart, meeting the requested 1,000-block minimum between generation
reference positions. This is not distance between the structures' outer walls.
The spacing rule applies in all worlds using this mod. Existing saved starts
keep their old positions, so the guarantee is between starts generated with
the new placement; it does not cover pairs involving older starts.

The installed 1.3-LTS data also references `minecraft:fallen_tree`, which does
not exist in 1.21.1 and otherwise prevents registry loading. TD converts only
that branch of `keeb_struc_lush:column_ruins_feature` to a vanilla debris pile,
preserving its material palette and selector probability. This decode repair
applies before world selection, including ordinary worlds; it does not edit
the installed mod JAR. Other surface-marker variants remain unchanged.
The two affected LCR loot tables also map unavailable colored bundles to plain
bundles and resin clumps to clay balls, retaining their weights and counts.

Run the `lush-ruins` and `lush-ruins-data` fast checks, then use the Streams
suite's `--lush-cave-ruins-audit` with the installed LCR JAR in a fresh fixture.
The audit requires a native random-spread start, underground-jungle generation
anchor, physical mud bricks after FULL generation and structure NBT round-trip.
The pre-spacing 2026-11-14 fixture with LCR 1.3-LTS, Streams 2.17.3, Terralith 2.6.2,
Lithostitched 1.8.1 and C2ME on NeoForge 21.1.264 passed this combined lifecycle:
229 native pieces across 88 FULL chunks, 5,106 physical mud bricks, both repaired
loot tables loaded, and 100 subsequent river-settlement ticks. This fixture is
not evidence of compatibility with every mod in the player's full instance.

## 독립형 자연 지형 (1.21.1)

새 월드에서 **Terrain Diffusion · 자연 지형 (독립형)** 팩을 켜면 설정 6으로 자체 숲과 동굴, 기본 바다와 해안을 사용한다. 지역마다 암반과 지층이 달라지고 절벽에서는 약한 층이 더 많이 깎인다. 기존 월드는 설정 1~5와 사용하던 모드·팩을 그대로 둔다. RPG 구성의 별도 구조물 목록과 비교 절차는 [현실 지형 안내](tools/realism/README.md)를 따른다.

## Terralith compatibility (1.21.1)

The base TD preset saves `biome_profile: 2` in the overworld biome source.
On the legacy climate map, ID 31 selects `terrain-diffusion-mc:dry_grove`,
which retains TD's warm, dry grove and its spruce features. Vanilla worlds use
Minecraft's snowy `minecraft:grove`. Existing TD worlds without the field
keep ID 31 mapped to `minecraft:grove` when generating new chunks. Their
already-saved grove palettes keep the same key and now get its vanilla weather.

In new natural-biome worlds, cold inland shelves use the drop toward nearby
lower terrain when calculating alpine tree cover. The calculation uses smooth
elevations already loaded for the tile and distances in model metres. A level
cold plain and a sheltered valley floor retain their existing climate response.

Minecraft 1.21.1 reads `noise_router.initial_density_without_jaggedness` for its
preliminary surface. It must use the TD density function. The newer
`preliminary_surface_level` field is ignored on this version; leaving the former
at zero prevents Terralith's `above_preliminary_surface` rules from applying
(for example, gravel beaches become fallback grass). The compatibility generator
checks this contract before writing the pack.

Legacy Terralith land groups use globally addressed, jittered 128-block regions;
water remains local and beaches require smooth ocean terrain within 24 blocks.
The diffusion elevation and vanilla biome classification remain local. A TD-only
carver guard retains the upper eight solid blocks of lowlands from sea level to
eight blocks above it, preventing flooded cave openings from peppering flat
coasts. Deeper caves, higher cave entrances, and native Streams features remain
enabled. These generation changes require fresh chunks; use a new same-seed
world for comparison rather than mixing old and new generation.

New compatibility-preset worlds enable `natural_biomes: true`. Their land uses
23 ecological biomes controlled by a continuous TD climate field, with a filter
radius of 512 model pixels (1024 game blocks at scale two, rounded up to coarse
cells). Ecological biomes share the ordered ecological vegetation list. Each
has its own grass and tintable leaf colors in `tools/ecology/generate_biomes.py`.
Minecraft's biome blend setting smooths their edges. Climate, elevation, slope
and local patches control stand density, tree forms and understory. Glacial
highlands can develop shallow snow and ice layers with narrow fissures, leaving
steep rock exposed. Along rocky shores and gravel beaches, local sediment can
extend into the first four blocks of water depth.
Saved biome IDs, F3 biome names, feature ownership and biome locate results
remain exact. The final TD soil pass feathers surface materials by up to two blocks
across boundaries between natural TD land ecology biomes; it never borrows aquatic,
cave or non-TD climate, and keeps the target column's elevation and slope. Terrain
heights and native Streams generation stay in their existing generation paths.

The four appended wetland identities are `reed_marsh`, `freshwater_swamp`,
`mangrove_swamp`, and `riparian_forest`; the original 19 numeric IDs stay stable.
Their soil, canopy and plant blends use continuous habitat weights on both sides
of biome boundaries. They retain a shared water tint. Immutable
terrain samples estimate sheltered sea contact and valley-floor convergence;
cold, arid and steep sites are excluded. This is a drainage-suitability proxy,
not simulated groundwater, tidal salinity or an exact map of later Streams
channels. Aquatic decoration additionally checks actual water and support.
Never query later Streams generation from the initial biome classifier: that
would make selection depend on generation order or recursively request terrain.
The wetness and marine fields must survive ecology cache eviction, cropping and
terrain replay; replay tiles now use format 4, retain nullable wetland water
planes, and reject older snapshots.
Existing chunks retain their saved biomes; inspect fresh chunks for this change.

On Windows x64, the in-memory ecology cache uses the bundled Rust LZ4 codec.
Other platforms and failed native loads use DEFLATE. Add
`-Dtd.ecology.disableRust=true` to use DEFLATE for one launch.
To rebuild the Windows library, run `cargo build --locked --release
--manifest-path common/src/main/native/ecology/Cargo.toml --target-dir build/ecology-native`
on Windows x64 and copy `build/ecology-native/release/td_ecology_trial.dll` to
`common/src/main/resources/native/windows-x86_64/td_ecology.dll` before the normal mod build.

Valley habitat uses a 16-block-radius mean height field and 16-block slope
differences inside the existing global terrain halo. Block-scale slopes previously
fragmented freshwater swamp and riparian labels into isolated quart-sized spots;
applying the same slope exclusion again in the ecology classifier compounded it.
Keep the habitat filter separate from terrain, shore and climate samples, and do
not reapply the local slope to wetness. Physical plant support still uses the
actual blocks. The chunk profiler's `--wetland-spatial-audit` automatically runs
`tools/test_macro_context.py` and analyzer checks before launch, then produces
connected-area, isolation and transition metrics from the actual CSV. Use
`--wetland-baseline` for input-checked comparisons at inherited sites; manually
chosen `--wetland-sites` require a matching `--wetland-seed`. See the
[spatial audit procedure](tools/chunk_profile/README.md#wetland-spatial-audit).
These grids require quality review and measure local habitat distribution, not
rendered scenery or global biome frequency.

The `wetland-coherence-fix-20261115` comparison sampled 262,144 points in four
fixed 1024-square-block windows. In the freshwater window, the largest connected
swamp grew from 96 to 2,896 block² and riparian forest from 208 to 1,920 block²;
the 90th-percentile adjacent wetness change fell from 0.497 to 0.126. Mangrove
component areas stayed unchanged. This is a local habitat comparison: different
generation order produced small numerical drift (up to one sampled height block),
so it is not a byte-equivalent terrain or performance comparison. See the
[comparison](build/chunk-profile/wetland-coherence-fix-20261115/wetland-analysis/before-after.png)
and [reviewed evidence](build/chunk-profile/wetland-coherence-fix-20261115/reviewed-evidence.json).

Inland wetness is drainage suitability, not measured flood depth. Do not use it
alone to turn every saturated basin into reed marsh: that confines freshwater
swamp to a thin transition contour. The continuous moisture field now blends
open marsh with wooded swamp, keeping humid basin cores wooded. Inland biome
admission considers their combined weight so the blend cannot open dry gaps.
Feature weights use cached moisture rather than already-blended tree cover or
discrete biome labels. The reed showcase uses a seasonal climate to retain its
open canopy.

Natural-ecology worlds now shape shallow wetland terrain before density filling.
`WetlandTerrain` shares the existing freshwater/mangrove habitat weights: coastal
wetlands use sea level, while freshwater uses a stable local minimum over a
160-block halo. Sea-level freshwater floodplains are admitted too. The planner
lowers suitable columns by at most four blocks; coherent dry hummocks and partial
cuts preserve gradual banks. Upsampled worlds calculate water planes from the
same final elevation detail used by density, while habitat retains smooth terrain.
Ground-only, partial and full sampling must agree on both shaped heights and water
planes at scales 1?6. Worlds without `natural_biomes` retain unshaped terrain.

The fluid picker fills only the shallow band below an elevated wetland surface;
coastal water uses the native sea-level picker. Carvers preserve shallow natural
water beds. `eco_surface` decorates existing shallow water with suitable mud and
wetland trees can root in one or two source-water blocks over natural substrate.
The earlier chunk-local `WetlandPools` feature is no longer invoked: it cannot
produce a continuous flooded landscape across chunk boundaries. Existing chunks
retain saved terrain and vegetation; inspect fresh chunks for this change.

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
The [paired sections](build/marsh-river-nov21/before-after-r2.png) and
[scoped review](build/biome-review-marsh-river-nov21-r2-copied/review.json)
record the remaining stepped banks; this candidate was not visually accepted.
The subsequent R6 experiment graded **connected** pond water to the channel,
retained the divide around separate pools and lowered water beneath a canopy. Check
full fluid properties: waterlogged seagrass is not an open face, and a falling
column beside a high source is not itself a source. Count literal open faces
under trees as well as in open terrain. In the later copied-cache
[saved-block comparison](build/marsh-river-nov21/r6-spatial-physical-after.json),
the overlap and terminal windows each went from three exposed fluid faces
at least two blocks high to zero. The tip source settled at Y62 and the separate
control pond stayed at Y65. The [height maps](build/marsh-river-nov21/marsh-confluence-r6.png)
show those measurements. The player's subsequent ground-level view at
`(555,73,227)` revealed long one-block steps that this metric cannot detect.
For crossings, use the original wetland surface **and bed** as the reference:
matching the river's level by lowering the pond is a failure. Check the dry
approach separately against nearby soil banks, excluding trees and vegetation.

In Streams 2.17.3 the saved graph around `(572,224)` runs **north out of**
the pond. The model water level is exclusive; a level of 67 corresponds to
Streams `ColumnPlan.waterSurfaceY=66` and saved water at Y66. Fit the dry
reach before carving and leave the original wet bed alone. The
[fixed outlet check](tools/biome_iteration/fixed_marsh_outlet.py) tests a
continuous water path through both formerly dry rows. In the save-16
[comparison](build/marsh-river-nov21/paired-reference-vs-r2-final.json),
all 2,887 originally wet columns in the 96×96 reference area kept their water
and bed heights. The [independent review](build/biome-review-marsh-channel-crossing-nov21-r2/review.json)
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

The [independent visual review](build/biome-review-nov22-marsh-bank-r2/review.json)
returned **revise**: the river notch still ends against aligned grass ledges
and the swamp mouth retains a square opening. The second and third reported
sites meet the repair criteria. The next design question is the **plan-view
outline** of the low shore and its transition into the mouth, not another
reduction in wall height. R1 and R2 were the two rounds of this same report
even though the R2 ledger task name has an `-r2` suffix.

At natural scale one, the freshwater outline is shared by full, sparse biome
and ground-only reads. Round the elevated rim and short blind branches against
the **original** water mask, then crop the padded result: using newly flooded
cells as donors makes the result depend on tile order. Small isolated pools
and existing wet floors are controls. The shore setback varies smoothly along
the bank, following the coordinate-warp idea in
[GPU Gems 3](https://developer.nvidia.com/gpugems/gpugems3/part-i-geometry/chapter-1-generating-complex-procedural-terrains-using-gpu).
At a Streams mouth the continuous network grade and the integer carved surface
are different quantities (the reported arm has water at Y70 entering Y68).
Use the native water/bed levels to fit the shallow fringe, preserving the
network grade. Compare saved outlines with `tools/biome_iteration/marsh_outline.py`
and `marsh_outline_compare.py`: count parallel low ledges and the contiguous
two-block-wide arm, separately from tall faces and water continuity.

Against R2 in the [fresh modpack capture](build/chunk-profile/nov22-marsh-outline-followup-final-compat/launch-result.json),
both paired ledges disappeared. The longest low shore at the mouth fell from
11 to 4 blocks, and the longest two-wide band from 11 to 1. The mouth still
has a constriction at X904 before it opens onto the pond. The notch retains
a 6-block flush edge at X669–674, Z470 (target 4), so the [frozen physical
criteria](build/nov22-marsh-metrics/outline-final-comparison.json) did not all
pass. The old outlet still has a 15-cell path and the isolated pond still has
62 wet cells. For the 2.17.3 mouth guard use `RiverEngine.lakeSurfaceAt(x,z)`
with `Integer.MIN_VALUE` for no lake; the older `lakeAt(x,z)` adapter fails
only when a native column first qualifies for widening.
The [independent review](build/biome-review-nov22-marsh-outline-followup-final-compat-compatible/review.json)
inspected all 47 images and returned **revise**. The straight shelf by the tree
at the notch and the abrupt width jump from 2 to 15 at the mouth are visible
in the side views. Breaking a long two-wide reach alone does not demonstrate
a gradual transition. Keep the longitudinal width profile and the fixed
player views together when evaluating a future change.

The pictured `structory:swamp_ruin` uses native beard terrain adaptation outside
its fixed stone templates. TD worlds now exclude that structure's native beard
from `StructureBeardifierMixin`, removing the broad artificial terrain halo while
preserving its templates. Ordinary worlds and other native structures retain their
existing adaptation. Validate actual template support and the surrounding terrain
in a fresh fixture; removing beard does not rewrite already-generated chunks.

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
validation. See [reviewed evidence](build/wetland-terrain-nov17-review/reviewed-evidence.json).

The `wetland-breadth-20261117-verified` full-pipeline run passed at scale one
with 289 installed mods. In the inherited freshwater window, swamp covered
35.13% of land and its largest connected component reached 220,592 block².
Reclassifying the historical inputs alone produced the same largest area versus
2,896 block² previously. This is connected valley habitat, not a filled rectangle:
the map-clipped component's approximate interior width is 25 blocks median and
88 maximum. Eight requested FULL chunks also contained 99 shallow mud-bed water
columns, 11 lily pads and four sugar-cane blocks. These are sampled distribution
and physical-block checks, not rendered scenery acceptance or global frequency.
See the [reviewed evidence](build/chunk-profile/wetland-breadth-20261117-verified/reviewed-evidence.json)
and [habitat map](build/chunk-profile/wetland-breadth-20261117-verified/wetland-analysis/freshwater.png).

The subsequent player-site reproduction at `3570,2175`, seed
`-2049264310295890081`, found that the installed JAR (`927326e7...`) still used
the old reed-first weights; the tested candidate (`61f29356...`) had not been
installed. In the same 128-by-128-block area, the actual saved world contained
592 freshwater-swamp columns (3.6%); fresh full-pipeline generation with the
candidate and 289 installed mods contained 8,192 (50%) across 64 FULL chunks.
See the [saved-biome comparison](build/wetland-player-nov17/before-after.png) and
[reviewed evidence](build/wetland-player-nov17/reviewed-evidence.json).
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
[installation receipt](build/wetland-player-nov17/installation.json).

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
[before](build/wetland-screens-nov17/shape-before/summary.json) and
[after](build/wetland-screens-nov17/shape-after/summary.json) measurements.
The matching `bab3066b...` JAR subsequently passed the settled river regression,
was installed with the previous `61f29356...` retained, and was opened in a new
`TD-Wetland-Fixed-20261117` preview. Both screenshot sites were also inspected
in the actual Prism client with the user's shaders; see the
[installation receipt](build/wetland-screens-nov17/installation.json) and
[preview review](build/wetland-screens-nov17/preview-launch.json).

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
[saved-block comparison](build/wetland-complete-nov17/review/paired-review.json).
The matching `e9450e2a...` build passed the settled 100-tick river regression
and was installed through the guarded installer; the prior `bab3066b...` build
was retained. Existing saves and unrelated mods were unchanged. The fresh
`TD-Mangrove-Review-20261117` preview starts at the reported `17583,127,3399`;
see the [installation receipt](build/wetland-complete-nov17/installation.json).

The separate `eco_wetland_groundcover` pass follows ordinary groundcover in all
23 biomes. Greeneries may replace ordinary groundcover without removing the
continuous wetland pass. It uses survival-checked vanilla sugar cane as reeds and
lily pads over shallow still water, including retained TD land with a Streams
river overlay. Mangrove trees require native propagule support and either a
real shallow water bank or actual mud in a strongly marine lowland. These features
do not create water. Shore takeover ramps canopy and wetland decoration together;
surface boundary dithering preserves the target column's wetness and marine fields.

TD-local structure adapters map Hopo lush/dripstone portals, Cataclysm amethyst
nests, Terralith oak cabins and Better Mineshafts lush/dripstone/mushroom variants
to the corresponding TD cave palette, and Structory swamp ruins to TD mangroves.
The adapters cover set retention, placement maps, generation predicates and fast
locate without mutating global biome tags. Supplementaries 4.1.1 galleons retain
their native exclusion checks while entering TD's normal reservation planner:
their audited placement subclass inherits the vanilla candidate grid. Check this
contract after a Supplementaries update with
`python tools/structure_placement/test_galleon_placement_audit.py --jar PATH`.
Use the `instance-compat` fast check and the Streams suite's
`--wetland-compat-audit` for live registry/planner and bounded full-chunk ecology
evidence. Explicit `--wetland-structure-target ID@CHUNK_X,CHUNK_Z` additionally
requires a native start and piece NBT round-trip; eligibility alone is not proof
that every structure was physically generated.

The fresh `wetland-review-server3` integration run on NeoForge 21.1.264 passed
with 222 installed server-compatible mod JARs, copied world settings and fresh
river caches. Its full-pipeline scan found all four new habitats naturally;
64 columns in four FULL chunks contained 17 mud blocks and 12 tree-log blocks.
The eight mapped structure predicates/placement maps and galleon reservation plan
passed. No explicit structure-start targets were requested, and the sampled
columns contained no water plants: this receipt does not prove every structure
start, aquatic decoration or client rendering. Client-only exclusions and their
startup failures remain recorded in the prepared fixture provenance.

Ordinary soil-covered hills retain forest potential: the slope multiplier now
tapers from rise/run 0.35 to 1.80 (about 19 to 61 degrees), retaining more than
70% at 0.85/about 40 degrees. Actual substrate and clearance still decide whether
a candidate tree survives; this does not plant trees on bare rock automatically.

Groundcover now uses one column-based climate pass after trees, replacing the
inherited biome-specific vegetation stage. Grass, ferns, flowers, berry bushes,
azalea, moss, mushrooms, dry shrubs, cactus and bamboo have overlapping climate
weights and spatial density patches. Placement respects dry air, substrate and
plant survival; grass and ferns cannot use sand even if another mod relaxes
survival. Coast, river and alpine terrain biomes remain outside this pass.
Cold tree cover, ground materials and snow follow the same regional cold state.
Altitude only supplies a bounded local temperature correction; it no longer
adds an independent snowline. Moisture separates snowy forest, woodland and
tundra, while terrain relief distinguishes exposed alpine ground.
Temperate woodland gains sparse coarse-dirt floor patches, and conifer podzol
uses the finer soil field. Grass and leaf tints come from biome resources.
Other mods can still inject decorations
through biome modifiers; those additions are not governed by this climate pass.
The old biome-specific stage also included incidental vines, melons, pumpkins
and sugar cane; this pass does not reproduce those placements.

`EcotoneContinuityTest` traverses all fifteen labels and checks expected plant
rates across moisture/temperature boundaries, cold treeline taper and spatial
continuity. These checks and the offline atlas do not replace a fresh-chunk
in-game placement/appearance check. Existing chunks are not rewritten.
Runtime probes with Streams 2.13.8 require NeoForge 21.1.173 or later (the
isolated ecology probe uses 21.1.249). The normal 21.1.80 compile target can build
successfully while that mod combination refuses to start; inspect the server
receipts and logs rather than relying on Gradle's successful task exit alone.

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

Model window overlap-add decodes coordinates once per contiguous row instead of
once per float. It preserves row-major addition order, including overlapping
source/destination arrays. `python tools/test_float_tensor.py` compares the
production implementation with scalar coordinate enumeration across offsets,
empty regions, dimensions and aliases. Add `--benchmark` for the isolated tensor
operation; those times are not chunk-generation times. Compare native cold runs
separately, preserving the same fixture inputs and requested checks.

Ecological soil and tree groves use world-seeded, warped 128-model-pixel fields
(256 blocks at scale two). Soil combines this with cached physical elevation,
slow horizontal drift and a small detail field, so patches follow relief instead
of independent small islands. Relative elevation and slope also adjust moisture
retention within bounded limits; regional biome labels remain stable. This is an
independent implementation inspired by the surface-mixing idea described by
[Pufferfish's Biome Dither](https://www.curseforge.com/minecraft/mc-mods/puffish-biome-dither).
Desert margins blend sand, coarse dirt and grass across moisture 0.14 to 0.38; the biome-label cutoff
at 0.30 no longer switches the entire surface at once. Dry grassland retains a
grass matrix, deep warm deserts retain sand, and moist conifer forests can have
podzol. Sparse woodland forms groves and openings, while dense forest keeps a
higher background tree probability. These are placement controls, not guaranteed
canopy coverage: tree survival and other mods still affect the final result.
Dry woodland spans moisture 0.52–0.65 instead of the former narrow 0.635–0.65
interval; changing its label does not jump the continuous tree-cover control.

The NeoForge beach feature attachment lets the surface pass repair dry sandy
shores even in pure beach chunks; rocky, snowy and humid shores retain their
substrates. Streams 2.13.8 bank correction wraps only its exposed top write,
using local water observations and the same climate/material field. Depth fills
and water geometry are unchanged; unsupported falling material becomes coarse dirt.

Generated seagrass has separate vanilla and audited Streams placement
guards in natural TD worlds. Marine beds use local water-column depth (up to
32 blocks) and the terrain's existing 96-block open-water ring as a shelter
proxy, not simulated waves. Exposed shallow sand is strongly thinned; sheltered
shallows retain patches. Cover rises smoothly toward the 8–16-block shelf and
fades from 16 to 32 blocks, without a depth-12 boundary. Tall seagrass is a
subset of the same beds and both halves are accepted or rejected together.
Freshwater short seagrass retains its existing policy, independent of sea level.
Generated sea pickles have a separate warm-marine policy: small reef colonies
and very rare bare-sand placements. Both the standalone and coral feature writers
are guarded. Coral's primary anchor and every subsequent block/fan write must be
in a water-containing or existing-coral warm-ocean cell, so a feature cannot
report success or decorate across an ocean boundary. The target must also retain
TD's native marine surface ownership (ocean ecology ID and negative elevation),
which excludes inland water left near a zoomed ocean-biome boundary. This does
not remove saved or player-placed plants or change kelp or ordinary Greeneries
grass.
The direct writers in Streams 2.17.1 and 2.17.3 use the TD policy.
On NeoForge with Streams 3.0.0-pre218, TD checks the short and tall seagrass
writes and bank templates before placement. At marine depths 1–5 it excludes
bare patches and fully exposed shallow sand. The extra restriction fades at
depths 6–7. Streams keeps its own selection for freshwater and depths 8+.
Existing plants are left in place.
The retained exposure field survives ecology crop/eviction and diagnostic terrain
replay; binary terrain snapshots are now v2 and old snapshots must be re-recorded.

Ecology IDs now include `snowy_boreal_forest`, `temperate_rainforest`,
`montane_forest` and `steppe` under `terrain-diffusion-mc:ecology/`. These are real
regional biome labels, available to `/locate biome`, not aliases. Elevation,
temperature and moisture select the subdivisions; the existing continuous cover
and surface fields still control transitions. Existing saved chunks retain their
biomes, so the new identities appear in newly generated terrain.

The client averages the 4×4 surface biome samples in each received chunk
and interpolates grass and foliage tints between nearby chunk centres.
Only TD ecology biomes contribute. Unavailable samples retain the local
colour. This leaves water colour, saved biome IDs and plant placement intact.
The temperate grassland palette also sits between dry and temperate woodland
for distant renderers that use a single colour per biome.

V7 wide river banks no longer add a dry block above the neighboring water for
containment. Protected dry soil on the outer slope can be lowered by at most two
blocks, retaining solid soil at the highest nearby planned water Y. Soil over
natural overworld stone is valid support; air, water and non-soil excavation are
still rejected. Steeper reaches retain additional bank relief. The
apron and material transition grow with river width and use coherent variation;
source, junction, structure and non-soil guards remain. Saved bank blocks are not
rewritten. Earlier river profiles retain their previous bank geometry.

With Greeneries on NeoForge, `NATIVE_GROUNDCOVER` in
`tools/ecology/generate_biomes.py` selects the vanilla patches for each of the
23 ecology biomes. The glacial list is empty. Tundra gets sparse short grass,
desert gets dead bushes and cactus, and pumpkins are limited to temperate
grassland and woodland. Freshwater swamps gain blue orchids and riparian forests
gain tall ferns. TD's wetland pass still checks actual water for reeds and lily
pads. Base vegetation runs in BEFORE_EVERYTHING before Greeneries' ADD-phase
patches. Without Greeneries, TD's climate groundcover remains active.

TD's groundcover and wetland colonies check the biome at the target block.
NeoForge also checks native patch spillover in WorldGenRegion, including Lush
2.2 direct writes. In tundra the short native grass mask admits at most 8%
of the coordinate range before existing climate and soil limits. The
`ecology_habitats` biome modifiers remove out-of-habitat grape, tomato and
flax patches only from TD ecology biomes. Optional placed-feature tags let
these mods be absent. These rules concern fresh chunk decoration. They leave
saved plants, player planting, bonemeal and subsequent growth alone.

On NeoForge, installing Naturalist also enables TD's built-in wildlife habitat
pack (checked against Naturalist 2.0.7). Ducks and catfish can use TD freshwater
wetlands, alligators and capybaras can use mangroves, and mammoths can use cold
grassland and snowy tundra. The pack adjusts Naturalist's species biome tags.
Naturalist still controls spawn weights, group sizes, block checks and disabled
species. Higher-priority datapacks can override the habitat tags.

The seven Greeneries grass/fern placements and nine restored vanilla groundcover
placements use `MOTION_BLOCKING_NO_LEAVES` to reach soil below a canopy. Native
providers, patch tries, counts, rarity and biome filters are unchanged. The seven
Greeneries resource overrides apply in every biome using those features; the
restored vanilla copies and soil thinning remain TD-specific.

Native grass/fern placements, including five overridden vanilla worldgen providers,
use a stable world-seed and block-coordinate acceptance mask: 100% on grassy
substrates, 50% on ordinary soil and 10% on barren soil. Retrying the same column
cannot turn a rejection into acceptance, and thinning does not consume the native
patch RNG. These are eligible-column proportions, not guaranteed grass coverage.
The surface pass reapplies the same decision when neighbouring vegetation arrived
before grass soil became coarse dirt or another substrate. This extends the
existing sand cleanup and removes both halves of rejected tall plants. The audited
Streams 2.17.1 direct grass/fern writers use the same decision. Reconciliation is
enabled only with the matching NeoForge/Greeneries placement hooks.
Vanilla survival and patch placement still apply. Bonemeal and original vanilla
flower providers are not thinned. Sand, red sand, their slabs and waterlogged supports are
excluded. Native configured providers remain registry references. To avoid feature
order cycles, placed-feature definitions are copied from vanilla 1.21.1 under
`terrain-diffusion-mc:greeneries_native/`; packs replacing those placement definitions
must update the copies too. Regenerate with `generate_biomes.py --vanilla <resources.jar>
--neoforge-output neoforge/src/main/resources`.

Substrate categories are datapack-editable block tags under `terrain-diffusion-mc`:
`greeneries_grass_soils`, `greeneries_ordinary_soils`, and `greeneries_barren_soils`.
Grass/moss slabs and Immersive Weathering grassy soils use 100%; dirt/rooted
dirt/podzol/mud slabs and loam/silt/earthen clay/mulch use 50%; coarse dirt/slabs
and bare sandy dirt/permafrost use 10%. Grassy variants take priority over other
soil categories. Optional mod entries do not require those mods to be installed.

Terrain Slabs 3.1.2 already provides BushBlock survival and bottom-slab rendering
offsets when `enableVegetationOnSlabs` is enabled. TD accepts its tagged soils
before the normal survival check; slabs are not globally added to `minecraft:dirt`.
Tags alone would not bypass TD's former full-block-only support check. The native
slab mod remains responsible for partial-block attachment and neighbor updates.

Natural TD worlds share one regional cold state across biome identity, canopy,
soil, understory, and snow. The existing regional temperature receives a smooth
local lapse correction bounded to two degrees; absolute altitude cannot independently
create a snowy island. Five cold identities cover snowy boreal forest, snowy boreal
woodland, snowy tundra, alpine tundra, and glacial highlands. Moisture separates
forest, woodland and tundra; cold plus terrain relief produces treeless alpine
ground, with glacial identity reserved for severe cold. Existing numeric IDs 1–15
remain stable and the four additional identities use 16–19.

Cold vegetation and substrate taper before the core snowfield. Snow coverage
changes through the central cold transition with two-block detail, sharing each
column decision between crown and floor. Aspect, slope and concavity from the
existing smooth-height halo only perturb this transition; they do not create
another broad noise mask. Cold terrain uses exposed gravel/stone and sparse low
vegetation; Greeneries and Lush retain their native warm-climate behavior.
Cold surface boundaries retain their own column climate instead of borrowing
a warm soil donor. Floor scans pass through branch tiers (at most 96 blocks).

Freezing now uses the same continuous local cold transition and deterministic
small patches as snow, instead of a binary temperature cutoff. Deep-cold water
still freezes completely; marginal water keeps openings without depending on
chunk boundaries. Light, fluid and cache-only weather guards remain unchanged.

Vanilla snow/freezing, Snow Under Trees 1.5.1, Simple Snowy Fix 2.2.1 and Snow!
Real Magic! 12.2.3 weather use the shared eligibility while retaining their light,
fluid and support guards. Weather uses a cache-only lookup: a miss preserves
existing snow/ice eligibility and never starts terrain inference or paints an
entire biome from its registry temperature. Generation still places one snow
layer and preserves SRM plant conversion. Existing chunks are not regenerated;
compare newly generated terrain for biome, canopy and soil changes.
Generation primes the current chunk's reference climate before the freezing pass,
including experimental partial sampling; runtime weather stays cache-only.
Client rain/snow particles still use Minecraft's standard biome precipitation type.

`/locate biome` retains Minecraft's candidate order, predicate and cave-height
checks while reusing the current terrain tile within one search. Disable this
reuse with `-Dtd.locate.biomeCache=false` for comparison. It reduces repeated
lookups, not the number of distinct AI tiles required for a cold search.
`/locate structure` retains its search order and exact structure-start checks.
With Async Locator installed, TD defers speculative terrain work while its shared
structure-check monitor is locked, then waits for `STRUCTURE_STARTS` off the server
thread. A unique chunk ticket and one-at-a-time admission keep verification alive
until completion; shutdown closes admission before the terrain provider drains.
This removes two server-blocking paths, but cold AI terrain and disk scans can
still take time. Tags such as `/locate structure #minecraft:village` are supported
by the ordinary command.

For ungenerated terrain, permission-level 2 users can use a separate bounded search:

```text
/td-locate biome terrain-diffusion-mc:ecology/temperate_forest 8192
/td-locate structure minecraft:ruined_portal 8192
/td-locate biome #minecraft:is_forest 32768 300
/td-locate biomes
/td-locate biomes 131072 45
/td-locate structure #minecraft:village 65536 600
/td-locate status
/td-locate cancel
```

The optional radius defaults to 32768 blocks (16–131072), measured on each horizontal
axis. The following optional time is seconds (1–1800, default 300). IDs and `#tags`
have registry completion; a tag accepts any member and reports the concrete matched
ID. Missing/empty tags are rejected. Nearby patches and progressively larger rings
retain local coverage as radius grows. Each batch of at most nine climate patches
is followed by detailed verification, so distant coarse work does not delay all
nearby verification. Only exact biome-source quart samples
or valid generated `STRUCTURE_STARTS` are reported. The result is not necessarily
the nearest. Biome samples can differ from later saved-chunk/F3 boundaries after
river processing. Concentric-ring and custom structure placements require vanilla
`/locate`; mixed tags explicitly report that these placements are skipped.

같은 월드에서 바이옴을 차례로 찾을 때는 기존 `/td-locate biome` 명령을 그대로 쓴다.
탐색 중에 확인한 바이옴이 다음 검색 범위 안에 있으면 그 좌표를 다시 검증해 알려 준다.
현재 위치에 이미 계산한 지형이 있으면 그곳도 먼저 확인한다. 처음 찾는 지역은 가까운 후보가
확실할 때 먼저 검증하고, 동굴만 찾을 때는 지표 기후 계산을 건너뛴다.
반경이 2,048블록을 넘으면 가까운 곳을 확인한 뒤 바깥쪽과 중간 거리 후보도 일찍 검사한다.
먼 거리에서 일치하는 바이옴을 발견하면 그 좌표를 바로 알려 준다.

`/td-locate biomes [반경] [초]`는 현재 TD 오버월드에서 나타나는 바이옴을 네임스페이스 구분 없이 한 번에 찾는다.
처음 발견한 바이옴마다 채팅에 좌표가 뜬다. 좌표를 누르면 입력창에 이동 명령이 들어가며,
엔터를 누르면 이동한다. 탐색이 끝나면 검증한 목록과 이번에 못 찾은 후보를 따로 보여 준다.
기본값은 반경 32,768블록과 300초다.
`/td-locate biomes 131072 45`는 동서·남북 각 131,072블록까지 45초 동안 탐색한다.
스케일 6의 자연 생태에서 반경이 일반 광역 탐색 한도를 넘으면, 먼저 안쪽 65,536블록을 살피고
아직 찾지 못한 지형 바이옴이 있을 때 남은 시간으로 바깥 구역을 탐색한다. 저장 청크는 처음부터 요청한 반경 전체에서 표본을 뽑는다.
자연 생태 프리셋에서는 생태 바이옴 23종뿐 아니라 바닐라 바다·해안, 테랄리스의 깊고 따뜻한 바다·자갈 해변·동굴,
설치된 지역 바이옴 오버레이도 후보가 된다. 등록돼 있다는 이유만으로 다른 프리셋용 희박림이나 테랄리스 육지 전체를 넣지는 않는다.
쇼케이스는 지정한 생태 바이옴과 그 설정이 유지하는 바다·해안을 대상으로 한다.
광역 기후, 고도, 해안선, 동굴 예측은 순서를 정하는 데만 쓴다. 좌표는 실제 바이옴 소스(지원되는 Lithostitched 래퍼 포함)의
quart 표본이거나, 이미 생성된 FULL 청크의 바이옴 데이터에서 확인한 표본(`생성된 청크에서 확인`)이다. F3의 보간된 경계와는 다를 수 있다.

Streams가 강·호수의 바이옴을 바꾸는 설정이면 강 후보도 포함한다. 소스 예측만으로 강을 발견했다고 표시하지 않는다.
이미 로드되었거나 저장된 청크의 일부를 검사하며, 청크를 새로 생성하지 않는다. 아직 생성하지 않은 지역이라면 강 후보는
미발견으로 남을 수 있다. 탐색 반경 안에 모든 후보가 존재한다거나 45초 안에 모두 찾는다는 보장은 없다.
기존 단일 대상 `/td-locate biome`와 구조물 명령의 동작은 바뀌지 않는다.
같은 지역에서 다른 바이옴을 이어서 찾을 때는 앞서 계산한 기후 후보도 재사용한다.
일괄 탐색은 아직 찾지 못한 바이옴의 후보를 우선 확인한다. 일부만 찾았다면 같은 블록에서
같은 반경으로 다시 실행할 수 있다. 이전 좌표를 다시 확인해 먼저 보여 주고, 남은 구역을
살핀 뒤에는 반경 안의 새 위치도 확인한다. 이어 찾기는 현재 월드의 최근 탐색 한 곳에 적용된다.

One search runs per server, with the chosen admission/verification time budget,
up to 81 climate patches, 256 detailed biome tiles or 128 structure-start requests.
Detailed work is shared across remaining batches so nearby misses do not consume
the entire work budget before outer rings are reached. Time can still expire first.
Structure searches enumerate native placement regions and share that calculation
between variants such as the five vanilla villages. Planning is limited to 32
regions per server task and 8192 per search, distributed across remaining patches
and placement groups. Additional angular samples fill gaps in the outer rings
within the existing 81-patch limit; this is still a sampled search, not an exhaustive
scan of every chunk in the radius. Range and time limits are unchanged.
An exhausted search does not prove absence. Already running native inference or
chunk requests must drain safely and can exceed that time; cancellation suppresses
results immediately and prevents another search until the worker drains. Structure
generation may internally need additional terrain. Background ranking reduces
unnecessary detailed generation, but shares CPU/GPU resources with gameplay and
cannot promise zero lag or a fixed speedup. Ordinary `/locate` keeps its usual
search semantics, with the Async Locator compatibility fix described above.

On NeoForge, the fifteen ecology biomes remove Immersive Weathering's raw-generation
`earthen_clay`, `sandy_dirt`, `loam` and `permafrost` placements. Those ore-style
soil patches replaced grass before TD's soil pass and escaped its vanilla soil
filter, producing competing patterns. Removal runs in NeoForge's REMOVE phase,
after ADD, with optional feature-tag entries for installations without IW.
Vanilla biome tags, other biomes, silt/aquifers and decorations remain intact.

NeoForge also checks the support of grass/fern candidates at `SimpleBlockFeature`
placement in TD ecology biomes. Its normal survival test remains in effect, but
sand (including Terrain Slabs' sand slab) is rejected even when another mod
permits survival there. The candidate
set includes vanilla grass/ferns and the optional Greeneries grass/fern tags;
reeds, cattails, dead bushes and cacti are not in this set. This is a generation
guard, not a cleanup of plants already stored in chunks. A saved-world audit
found both vanilla and Greeneries plants on sand; Greeneries' replacement
feature definitions alone do not establish which mod allowed their survival.

Towns and Towers 1.13.11 replaces all five vanilla village biome tags, which can
remove TD entries loaded earlier. NeoForge includes an additive village compatibility
pack at higher priority to restore the existing TD mappings, including legacy
`taiga_sparse`. It is required while T&T is installed and remains discoverable if
T&T is later removed. A deliberately higher-priority datapack can still replace
these tags. This does not change village spacing, weights, terrain checks, or
already generated structure starts. Check effective `Structure.biomes()` as well
as tag members when validating compatibility; a populated NeoForge modified-settings
object alone did not affect that getter in the tested mod stack.

In the earlier Structurify audit, version 2.0.42 with an empty per-structure `structures` list did not apply its
flatness/overlap filters to villages. Its global placement multiplier still applies:
1.4 turns a 34-chunk spacing into 47 chunks. This makes villages sparser but does
not explain missing TD entries in the allowed-biome tags.

### TD structure placement

TD owns structure reservations in TD-generated worlds. Independent structure starts
use horizontal bounding envelopes separated by at least 100 blocks, including
structures from the same namespace or structure set. A village's component houses
remain one assembly; they do not each require a 100-block gap. Pairwise rules use
the larger requested gap. Seed-based reservation priority is deterministic for fixed
candidate descriptors. Audited generators first assemble and validate a candidate without
loading neighboring chunks. Candidates that fail biome, density, footprint or terrain
checks do not reserve empty space. Arbitration uses the surviving assembly's actual
bounds, with a separate check that terrain influence areas do not overlap. Unaudited
custom generators retain conservative reservations.
An atomic final check also reserves each accepted start for its generator state,
including its terrain influence, until the server closes. This protects the gap even
if a mod's native assembly changes after a preflight cache eviction or concurrent
generation. Native layouts can differ between fresh runs; identical village interiors
or winner sets are not guaranteed when native descriptors differ. A failure after final
acceptance can leave a conservative in-memory reservation until restart.
Confirmed viable surface-step or explicitly ground-projected structures take priority
over underground candidates, so frequent dungeon grids do not consume scarce village
sites. Within each group, seed-based priority remains deterministic. This priority
does not opt a structure into terrain shaping or relax any distance rule.

`config/terrain-diffusion-structures.json` supplies defaults, also editable through
NeoForge's Mods > Terrain Diffusion > Config screen. Resolution is per field:
global, then namespace, then exact structure ID. Empty UI fields inherit. Example:

```json
{
  "version": 1,
  "enabled": true,
  "global": { "minGapBlocks": 100 },
  "namespaces": { "minecraft": { "minGapBlocks": 140 } },
  "structures": { "minecraft:village_plains": { "minGapBlocks": 180 } }
}
```

Namespaces are registry IDs, not display names: Epic Villages replaces Minecraft
templates, so its vanilla villages are configured under `minecraft:village_*`.

The **Village distribution** sub-screen edits `villageDistribution` in the same
file: `enabled`, `targetMeanNearestNeighborBlocks` (default 500),
`basicSharePercent` (default 70), and improved/legacy placement (`algorithmVersion`
2/1; new configurations default to 2). This opt-in
mode combines living vanilla-jigsaw villages into one seed-based candidate grid;
native locate uses that same grid. Original vanilla templates are isolated under
`terrain-diffusion-mc:basic_village_*` so Epic's replacement templates remain in
the distinctive group. Originals plus MMV form the basic group; Epic, T&T and
other living villages form the distinctive group. Alias biome tags additionally
admit matching TD woodlands without changing Epic's native biome tags.
The distance setting targets nearest-neighbor bounding-box centers, not a hard
500-block minimum. Terrain, biome and gap rejection still apply; actual accepted
spacing and group proportions must be measured, not inferred from grid spacing
or selection weights. Village settings refresh on world reload; aliases never
add a second native population when this mode is disabled.

Version 2 searches nine seeded candidate origins per common cell instead of four.
It retains one selected village per cell and all terrain, footprint and gap checks;
the extra origins look for viable ground rather than lowering placement standards.
Explicit version-1 configurations retain their original grid. Streams Reflowing's
`StructurePlatesPending` signal must escape speculative preflight: its chunk scheduler
waits for river data and retries. Treating that signal as an absent structure caches
a false rejection and can empty whole areas on a cold world. The optional
`run_preflight_tests.py <Streams.jar>` regression checks the real signal and cache retry.

Terrain rules are pinned at first TD world load in
`world/data/td-structure-placement.json`. Gap and density (`minGapBlocks`,
`spacingMultiplier`) changes from the GUI/default file apply on the next world load
to future generation, including existing worlds. Other rules, including enabled,
reservation radius and earthwork limits, remain pinned so partially generated starts
keep reproducible terrain. Multiplayer uses the server's defaults. Do not edit the
terrain pin in a populated world. Increasing a gap does not move previously placed
structures farther apart. A mean measured from accepted village centers does not
measure exploration coverage: clustered villages can satisfy it while leaving
large empty areas. Density audits must also report generated land area, viable
candidate cells and distances from land samples to villages; partial structure
starts must not be counted as fully generated villages.
At startup TD reads saved structure bounds from region files into a spatial index,
including starts from removed mods, without loading or changing those chunks. New
reservations also avoid these saved structures. Existing overlaps and floating
buildings are not moved or repaired. A corrupt/unreadable region stops indexing
rather than silently dropping its distance protection; large worlds can take longer
to open because saved chunk NBT must be scanned.

Defaults allow a maximum 112-block radius around the start chunk center, try up to nine
local jigsaw origins within that chunk (maximum offset seven blocks), and permit
at most three blocks of cutting and four blocks of filling. Existing worlds retain
their pinned terrain limits, including explicit two-cut/three-fill settings;
changing these defaults does not migrate saved structure policies. Foundations blend over
12 blocks; affected terrain and village paths are checked for at most one block of
rise over two horizontal blocks, with integer stair steps. Unsuitable candidates
are rejected before placement. `reservationRadiusBlocks` can be increased for large
native structures (up to 512); surface shaping must remain inside the existing
eight-chunk generation dependency. For audited candidates the radius limits accepted
extent and bounds the neighbor search; small buildings no longer occupy that entire
radius. Conservative custom candidates still reserve the full envelope.
새로 생성하는 구조물에는 지형 보정 규칙 6을 저장합니다. 이전 규칙 1~5로
저장한 구조물은 원래 방식으로 이어서 생성합니다.

TD 월드에서 외부 모드의 지상 구조물이 허용한 바이옴이 **하나도 나오지 않을 때**,
TD는 바닐라 육지 바이옴과 같은 태그를 물려받은 생태 바이옴을 찾습니다.
예를 들어 바닐라 사막만 허용하는 유적은 TD 사막에서도 생성할 수 있습니다.
구조물 배치와 위치 찾기에 같은 조건을 씁니다. 이미 생성 가능한 바이옴이
있으면 모드의 범위를 유지합니다. 기존 개별 호환 규칙이 우선합니다.

`surfaceMode`의 기본값인 `AUTO`에서는 높이 차이가 0이고 지표면에 맞춰
생성되며 지형 보정을 요청하는 표준 직소 구조물이 보정 대상입니다.
바다나 강에서만 생성되는 구조물은 원래 배치를 유지합니다. 고정된 단일
템플릿이 구조물 블록(`minecraft:structure_block`)만 무시하는 경우에도
실제 바닥 모양을 계산합니다. 지형이 맞지 않거나 다른 구조물과 너무
가까우면 생성되지 않을 수 있습니다. 이미 생성한 청크는 바뀌지 않습니다.

Realm RPG Fallen Adventurers의 해골과 지하 방은 모드가 직접 배치합니다.
이 모드의 구버전 파일에서 바닥 조건이나 교체할 블록을 지정한 태그가
`tags/blocks`에만 있으면
게임이 읽을 수 있게 연결합니다. 같은 이름의 `tags/block` 파일이 있으면
그 파일을 우선합니다. 이 처리는 블록 태그를 불러올 때 모든 월드에 적용되며
지하 방에 지상 구조물용 평탄화를 적용하지 않습니다.
Fallen Adventurers의 원본 JAR을 사용해 다음 명령으로 확인할 수 있습니다.

```text
python -B tools/structure_placement/run_legacy_placement_block_tags_tests.py <Fallen-Adventurers.jar> --java-home <JDK>
```

Policy 5 added a contact check. For audited rigid template contact
masks of at least 16 columns, a candidate is rejected if more than half of a
piece's actual contacts need two or more blocks of cutting/filling. The existing
local retry sequence then tries another layout/site. Small decorations, paths
and unaudited whole-box fallbacks are not scored this way. This favors land that
already fits each building over broad raised platforms; it can reduce accepted
structures on difficult terrain. The rounded contour may extend two cells beyond
the nominal axis-aligned radius, and two additional untouched cells are sampled
to validate its join to the surrounding terrain. Saved policies 1–4 retain their
existing planning behavior.

As in policy 4, after native placement, audited rigid,
unprocessed `SinglePoolElement` templates may repair up to `maxFillBlocks` of AIR
or dry replaceable ground plants
immediately under their actual bottom-layer soil. Repairs require an accepted TD
foundation column, an unchanged template soil state and two natural footing blocks;
they never replace fluids, other materials or another component's interior. Roofs,
terrain-matching roads, legacy templates and saved policies 1–3 are unchanged.
This addresses shallow voids below soil platforms without raising arbitrary terrain
or retroactively repairing saved structures.

As in terrain policy 3, grade intervals use the same integer
1:2 rounding as the final slope check, avoiding false rejection of adjacent
foundations one block apart in height. Saved policies 1/2 retain their original
plans. Cut/fill, support, and one-/two-column slope checks remain mandatory.
As in policy 2, audited template contact columns
replace rectangular roof/air footprints, and terrace contours have rounded corners
with gentle world-coordinate variation. Every edited contour remains inside the
varied rounded blend distance with a two-column grade-validation halo. Saved policy-one starts
retain their original rectangular terrain plan when remaining chunks generate.
Native moss rules are audited by their complete codec semantics: replacing only
cobblestone with mossy cobblestone preserves a template's contact mask. Merely
trusting a processor-list resource ID would allow datapack overrides to bypass
geometry checks. The original 4x3x4 well-bottom piece, when directly below and fully
covered by a rigid village parent, is an underground shaft rather than another
surface foundation. It retains voxel collision and external reservation checks.
Both refinements apply only to new policy-two terrain plans; processed policy-one
foundations keep their conservative boxes. `run_moss_tests.py` checks original
vanilla rules and rejects AIR/input/NBT mutations.
Exact native jigsaw candidates can try deterministic alternate layouts within the
same nine-attempt budget. The first attempt keeps the native layout seed; later
attempts derive only the assembly RNG, leaving terrain and the shared population
grid on the original world seed. Custom structure implementations retain native
seed semantics.
`spacingMultiplier` thins candidates approximately by its square; it does not
reproduce Structurify's placement-grid spacing changes. The default `1.0` adds no
thinning; `1.4` retains about 51% of candidates before other checks. Do not migrate a
Structurify spacing multiplier blindly when normal exploration density is desired.
All seven vanilla ruined-portal variants default to `2.0`, retaining about 25% of
their candidates and therefore doubling their typical generation distance. An
explicit per-structure `spacingMultiplier` overrides this default.

Distance arbitration covers registered structures using standard random-spread or
concentric-ring placement, plus the inspected Cataclysm random-spread and YUNG
desert temple, jungle temple and stronghold subclasses. Raw reservations use their
seed-based grid origins; native biome, ring and exclusion checks still gate actual
generation. Preflight is limited to audited vanilla structure implementations and
vanilla placement predicates whose exclusion targets are also audited. The inspected
YUNG API 5.1.9 jigsaw assembler and Better Mineshafts 5.1.1 assembler are admitted only
when their audited class resources match the expected hashes; updates fall back to
conservative handling. Strongholds and other custom generators retain conservative
handling; a vanilla jigsaw structure can still use another mod's templates.
Do not invoke YUNG's biome-search predicates while
enumerating competing reservations: that would cause distant terrain generation
during arbitration.
Unknown placement implementations are rejected. AUTO
terrain shaping requires explicit ground projection, zero height offset, and
standard jigsaw pieces; underground, aquatic, airborne and ambiguous custom
structures retain their native terrain behavior. `surfaceMode` can be `AUTO`,
`PRESERVE`, or explicitly `SURFACE` for a known suitable structure. Custom features
that write buildings directly bypass the structure pipeline and need their own
adapter. Exact rigid legacy templates without custom processors use occupied-block
collision checks across all palettes, so overlapping empty template space does not
cancel a whole village. Unknown pieces and processors retain conservative bounding
checks. Different-height overlapping foundations still fail the terrain check;
native underground room/corridor intersections are preserved. Verified entity-only
legacy templates are not treated as buildings or foundations. This is not a universal
repair for every mod's custom generator.

Two native template routes need separate handling from TD's foundation shaping.
Structory's `abandoned_chapel` runs in RAW_GENERATION and writes its own grass/dirt
pad. For its known rigid, unprocessed chapel templates, TD omits landscaping-only
columns (including their AIR and plants), retaining the original ground instead.
Columns containing architecture in any palette keep their buildings, walls and
gravestones; template soil at an existing natural block inherits that substrate.
Terrain-matching connectors, custom processors and non-TD worlds retain native
placement. This is a chapel-specific adapter, not a general template rewriter.

YUNG Better Ocean Monuments converts template AIR below sea level to water. Its
115-by-126 start envelope can therefore excavate a rectangular hole across a coast.
Before accepting `betteroceanmonuments:ocean_monument`, TD checks every footprint
column for continuous sea-level water and a floor no higher than the structure's
lowest Y plus `maxCutBlocks`. Shallow/land columns or an insufficient sample budget
reject the entire candidate before block placement. This reduces monument sites
to sufficiently deep open water and leaves the monument's rooms/processors intact.
The rule uses native base-height queries, never neighboring chunk generation.
Existing generated structures/terrain are not repaired by either change.

새 모드의 구조물로 바닥과 위치 찾기를 검사하려면 검사 원본 폴더의
`verify-structure-namespace.txt`에 모드 ID를 쉼표로 구분해 적습니다.
`prepare_fixture.py`로 새 검사 월드를 만든 뒤 거리 검사를 실행하면 지정한
모드 중 보정된 구조물 한 곳을 검사합니다. 한 조각짜리 유적도 포함합니다.
해당 구역에 대상이 없으면 검사가 실패합니다. 마을만 조사하는
`village-census-only.txt`는 이 검사에서 제외하세요.

The `structure-site` fast check covers the full monument envelope and a single
shallow corner. A density fixture with `verify-structure-sites.txt`, Structory,
Better Ocean Monuments and YUNG's API also exercises the loaded native templates;
its template checks use controlled substrate, not a visual screenshot assertion.

Run `python tools/structure_placement/run_tests.py` and
`python tools/structure_placement/test_config.py` for geometry and config checks.
The opt-in `tools/structure_placement/probe.init.gradle` fixture additionally checks
actual STARTS, saved policy markers, pairwise distances, support after CARVERS,
and physical support after FEATURES and restart.
Keep diagnostic source out of production builds. A probe passes only when its JSON
reports success with actual adapted structures; Gradle success alone is insufficient.
Ensure fixture `generate_features` is enabled and supply cached model assets before
launch. Visual acceptance and custom-mod behavior still require an in-game check.
Terrain plans deliberately use an unmodifiable defensive `HashMap` copy: packed
X/Z `Long` keys collide heavily (`x ^ z`). JDK 21 `Map.copyOf` uses linear probing
and was observed spending most worldgen time in `MapN.probe` during neighborhood
grade checks. Preserve treeified hash bins; descriptor fingerprints sort keys
independently. A packed 128×128-grid lookup check reproduced the slowdown.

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

Lithostitched redirects vanilla jigsaw assembly, so alternate origins are captured
in `JigsawStructure.findGenerationPoint` before that redirect; the vanilla fallback
must not apply the offset twice. Shape terrain before surface painting, not after:
post-paint material filters can skip terracotta and leave accepted foundations
unsupported. Cave carving runs after SURFACE and can remove even unchanged building
ground, so CARVERS composes a bounded protection mask for verified support and
sampled slope endpoints, retaining other masks. SURFACE/CARVERS may inspect their
existing radius-eight STARTS dependency, but must never request neighboring
REFERENCES or recursively generate neighboring starts. Check actual blocks after
CARVERS, not only SURFACE heights; after FEATURES, buildings themselves change
heightmaps, so verify foundation blocks instead of comparing roofs to ground heights.

A fresh-world follow-up identified Lush 2.2's `lush:lush_vegetation` as a
separate direct-write route. Lush treats unknown ecology IDs as boosted
grass/fern groundcover and does not use `SimpleBlockFeature`, so the ordinary
Greeneries placement hook cannot govern it. On installations with the audited
Lush `2.2` and Greeneries, TD restores that feature only in its natural
ecology biomes through a TD-owned placed-feature holder. The clone retains
Lush's configured feature and original count-40 placement chain; the distinct
holder prevents cross-biome feature-order cycles. Each attempted plant then uses
the actual target biome and shared soil categories, with a Lush-specific ordinary-soil rate:
100% on grassy soil, 30% on ordinary soil, 10% on barren soil, and 0% on sand or
fluid-bearing support. This uses the same seed/coordinate mask as Greeneries
and surface reconciliation, so repeated Lush attempts cannot bypass a rejection.
The shared soil tags include the supported Immersive
Weathering and Terrain Slabs variants, and one decision covers both halves of a
tall plant. Other Lush versions fail closed. Installations without Greeneries
retain the previous TD suppression. Lush 2.2 mushroom scatter also checks the
target habitat. Rocks, non-TD biomes, providers and placement counts remain unchanged. This scoped adapter
does not assert vegetation-density parity between different biome types.

Hybrid Aquatic `1.7.4` with Lithostitched `1.8.1` wraps the biome source.
TD identity/settings checks recognize that audited wrapper while biome queries
still use its actual injected result. This keeps the ecology/Lush and shoreline
policies active; exact-source fast locate and preview optimizations remain
restricted to their original source type.
On new worlds, the marine adapter supplies continentalness from raw TD seabed
height to Hybrid Aquatic's native carver and biome predicates. The native trench
band occupies pre-carve depths 48–64 blocks; matching-only vanilla aliases allow
Terralith marine biomes to participate. Native marine generation is retained.
This does not reproduce vanilla climate distribution or guarantee every cave
biome. The per-world `data/terrain_diffusion_hybrid_aquatic.properties` marker
persists admission and seed before generation; initialized worlds without it
are not retrofitted. Invalid markers or disabling biomes for an enrolled world
abort startup to avoid silently changing future terrain. Validate marker and
sampling logic with `tools/hybrid_aquatic/test_world_profile.py`, `test_profile.py`
and `test_density.py`; native generation requires the opt-in Streams probe's
`hybridAquaticAudit`, `hybridMarineAudit` and `lushDensityAudit` checks in a fresh
fixture containing Hybrid Aquatic, Lush, Greeneries and their dependencies.
The fresh seed-12345 integration fixture generated ecology land, shallow ocean
and `hybrid_aquatic:warm_trench` chunks successfully. At the trench sample the
pre-carve boundary was Y=9 and the carved ocean-floor boundary was Y=-38;
shallow/land density boundaries remained unchanged. The native Lush audit passed
all nineteen ecology registrations and soil/fluid placement checks. These are
bounded server-side generation checks, not a visual or full-client performance
benchmark. Candidate selection must use signed raw coarse elevation: the broad
ecology climate field clamps negative ocean elevation and cannot rank sea depth.

Hybrid Aquatic's `bull_kelp`, `delesseria` and `sargassum` originally evaluate
`noise_based_count` once at the chunk origin, producing rectangular density
steps. The optional adapter replaces that count with 48 candidate attempts and
thins candidates using a seed/species-specific continuous world-coordinate
probability field. It runs only in natural-biome TD Overworlds and only for the
original registered four-modifier chain (120/80/0 noise count, in-square,
OCEAN_FLOOR, biome). Changed datapack chains and other features retain their own
rules. Native biome, water, support and stem-growth checks remain in place;
saved chunks are not rewritten, and density parity with the original is not
claimed. Run `tools/hybrid_aquatic/test_kelp_policy.py`, then
`tools/memory_probe/run_compat_probe.py <fresh-fixture-name> --kelp` for the
combined native marine/Lush checks and virtual-ocean native kelp placement audit.
The latter validates all three registered features, fixed candidate counts,
nested scope restoration, dry rejection and excluded-biome rejection; it does
not replace visual acceptance in a client. Fresh fixtures prepared with
`tools/structure_placement/prepare_fixture.py --family streams-probe` must retain
`data/terrain_diffusion_hybrid_aquatic.properties` along with `level.dat`:
omitting the admission marker from an initialized world correctly disables the
marine adapter and invalidates the fixture.

Vanilla `minecraft:kelp_cold` and `minecraft:kelp_warm` need a separate fix:
the Hybrid Aquatic adapter does not affect them. Their original chunk-origin
noise count is replaced with 64 candidates and seed/species-specific continuous
world-coordinate thinning in natural-biome TD Overworlds. The original
120/80 or 80/80 noise count, `in_square`, `OCEAN_FLOOR_WG`, `biome` chain must
match; custom chains retain their rules. Native water, support and biome checks
still apply. Shallow shelves with at most six water blocks receive no kelp;
depths seven through twelve smoothly restore the original deep-water probability.
Only the candidate column is inspected, at most twelve blocks upward. This is a
depth-based shelf policy, not a measurement of horizontal distance from land.
Hybrid Aquatic's tall `bull_kelp` uses the same shelf exclusion; its shorter
`delesseria` and `sargassum` retain their existing placement policy.
This changes density and new generation only, not saved kelp.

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

`_WG` heightmaps stop updating after CARVERS, so neighbor decoration can exist
above the ground when the later ecology surface pass converts it to sand. That
conversion explicitly clears only grass/ferns and a matching double-plant upper
half; it does not clear shrubs, aquatic plants or rewrite saved chunks.

Greeneries reeds/cattails also retain vanilla survival checks and use a
world-coordinate density mask on TD natural worlds. Ocean/beach candidates are
rejected; river/swamp and other sheltered banks keep patchy vegetation. This is
a biome/substrate approximation, not a simulated salinity field. Fine reed patches
use fixed block distances so large terrain scales do not inflate individual clumps.

For Nature X Depth's elevated-river cattail rendering, enable the resource-pack
overlay `compat/nature-x-depth/terrain-diffusion-nature-x-depth` above Nature X
Depth, with NeoContinuity `3.0.0+0.0.1+1.21.1.neoforge` enabled. All five cattail
rules and their base masks share a local water-depth condition and explicit
freshwater biome restrictions. The root must be 0.5 or 1 block below the nominal
source-water surface, with no fluid cell above. Stock Nature X seagrass represents
the 1-block case; 0.5 requires a plant model on a waterlogged bottom slab in the
same cell. A slab below a seagrass cell is not treated as half depth. Source water
uses its nominal cell top, not the renderer's 8/9-block depression. Deep, flowing,
marine and unsupported plants retain ordinary seagrass. The optional client bridge
fails closed on other Continuity versions, leaving original seagrass visible.
There are no column scans or extra chunk loads. The separate surface-algae rule
retains its existing freshwater restriction. The source pack supplies the transparent
tile; the overlay is not standalone. This changes rendering, not block identity:
the block remains `minecraft:seagrass`. `NATURE_X_PACK` can point to the installed ZIP when running
`tools/ecology/test_cattail_compat.py` to verify those source resources.

Use `python -B tools/ecology/audit_offline.py` to compile the production ecology
math and render all fifteen profiles without launching Minecraft (JDK 21+ and
Python with Pillow required). Results go to
`build/ecology-audit`, with material fractions, spatial transition measurements,
tree-attempt probability maps and a climate classification map. The default
seeds are 91357, 0 and -71421 at scales two and five. These are synthetic diagnostic
inputs, not generated ONNX terrain or a simulation of other mods. The legacy
surface comparison represents the old TD soil rule only, excluding mod-added
soil patches. Existing saved chunks do not change when this generator is updated.
For observed block/biome maps, run `python -B tools/ecology/map_saved.py --world
"path/to/world" --x 5572 --z 1208 --radius 8`. This separate Pillow-based tool
reads 256 chunks, skips vegetation, and writes `build/ecology-audit/saved`; it
checks source-region hashes after reading and refuses output inside the save.
Its maps show existing blocks, not the outcome of regenerating that world.

In a Terralith-enabled world, ocean, gravel coast and steep rock retain selected Terralith
biomes; underground biomes retain the depth-based Terralith selector. The legacy
mode still represents all 95 Terralith IDs. The natural land palette intentionally
omits fantasy biomes. Terralith density functions are not applied.

Use the matching Minecraft 1.21.1 loader builds of Terrain Diffusion, Terralith
2.6.2, and Lithostitched (Terralith requires at least 1.7.7). For NeoForge, build
Terrain Diffusion with Java 21 using `./gradlew :neoforge:build -PuseDml=true`.
The Windows variant also requires the existing `libs/onnxruntime-dml.jar`.
The locally validated NeoForge 21.1.249 CUDA build uses
`./gradlew :neoforge:jar -PuseCuda=true -Pneoforge_version=21.1.249 --offline`
with the populated repository `.gradle` directory as `GRADLE_USER_HOME` and
normal project configuration. The native probe runners use the same cached
loader version and offline resolution.

Enable the generated pack in
`compat/terralith/terrain-diffusion-terralith-surface` **when creating a new world**,
then select the **Terrain Diffusion** world type. The pack supplies the surface
rules and enables `terralith: true` and `natural_biomes: true` in the preset's biome-source settings. Put it
above the source packs in the data-pack priority list. Terralith and Lithostitched
remain required: the compatibility pack does not bundle their biomes or features.

Terralith cave biomes and their decoration do not enable Terralith's original
cave-density/aquifer router. TD selects its own noise-settings key, with
`aquifers_enabled: false` and TD final density. The mountain-crossing river
feature described by [Tectonic](https://modrinth.com/mod/tectonic) and the separate
[Underground Rivers](https://modrinth.com/mod/underground-rivers) project is distinct
from both Terralith cave decoration and TD's optional deep subterranean streams.
TD V12's bounded native-detour shortcut is its own implementation, not an import
of either project's density or river code.

Both options are saved in the world's biome-source codec and default to false
when absent. Existing Terralith-enabled saves keep their legacy biome selection;
installing Terralith alone does not switch the biome selector. Do not
add this pack to an existing world expecting seamless conversion of old chunks,
or remove the required mods from a Terralith-enabled world. A missing required
biome fails at registry loading rather than silently changing new terrain.

For maintenance, use `python tools/terralith/generate_compat.py --help` to regenerate
the pack from a local Terralith JAR. The generated inventory and audit describe
source references and retained height assumptions. Tune biome distribution in the
legacy classifier's resource table. Natural ecosystem thresholds live in
`EcologyClassifier`; shared tree/soil controls live in `FeatureEcologyMath`.
Natural shores use a 24-block water-distance bound and fixed 64/96-block
neighbourhood measurements. Sheltered wet banks retain their land ecosystem;
exposed low shores select sand or gravel, and steep shores select stone. The
96-block water fraction suppresses small enclosed ponds, but is a finite local
heuristic, not proof of ocean connectivity; sufficiently large lakes can have
beaches too. `ShoreClassifier` changes biome/material selection only, leaving TD
heights and native Streams channels intact. Shore widths vary with exposure,
moisture and a coherent 768-block substrate field. Gravel now requires coarse regional substrate together
with sufficient exposure and relief, rather than appearing on every rolling coast
or half of cool flat coasts. This is a terrain-based approximation, not a calibrated
global gravel percentage: the widely cited global sandy-shore survey combines sand
and gravel in one class. `tools/ecology/ShoreFrequencyAudit.java` measures controlled
input scenarios; the optional density probe `-PtdShoreAudit=true` records paired
old/new decisions on actual terrain inputs. Existing generated chunks
retain their old materials; compare fresh chunks or a new test world after an
update. The compatibility pack must be updated along with the mod JAR.
On the audited Streams 2.13.1 renderer, natural-world point bars use a coherent
96-block sand/gravel field before both top and depth-fill writes. Original TD
gravel and stone shores override point-bar sand with their own substrate, even
after Streams changes the saved biome to river. This changes sediment material,
not channel geometry or water flow. Rocky Mountains' direct snow decoration is
selected only below freezing; warm steep terrain uses Granite Cliffs instead.

World Preview 1.3.1 reads custom biome colors from
`data/c/worldgen/biome_colors.json` (the shared resource stack, not a mod-namespaced
`worldgen` folder). Keep all 14 TD biome IDs registered there. NeoForge bridges
the audited 1.3.1 work queue to exact, center-first TD tiles, publishing each batch
through Preview's own storage. The pending tile queue is bounded and continues
across the viewport; uncomputed areas can briefly show N/A. Each preview owns its
seed, scale, pipeline and cache, while ONNX execution remains serialized. Closing
or replacing a preview invalidates publication without changing gameplay state.
Validate this in the real Preview screen: a standalone color parser cannot prove
the resource loader visits the path. `tdProbe.previewSessionAudit=true` additionally
checks session data and state isolation in the diagnostic server.

Regenerate the ecological biome resources with
`python tools/ecology/generate_biomes.py --vanilla path/to/minecraft_1.21.1_client.jar`.
For separate playable examples, the TD biome source accepts an optional
`ecology_showcase` name from `EcologyClassifier.BIOMES`, with `terralith=true`
and `natural_biomes=true`. It fixes biome assignment and feature climate to that
profile while retaining TD heights and slope-dependent vegetation. Omitted or
empty values preserve normal world generation. These are representative comparison
worlds, not samples of the natural biome distribution.
Showcase worlds retain native Streams generation, banks, river biomes and flow.
The selected ecology is the surrounding land biome, not a restriction that removes
rivers. Streams may replace saved biome IDs inside its channels with a river biome.
Prepare river terrain before installation; do not disable Streams to shorten initial
loading. Verify actual client entry as well as headless generation, since player
chunk delivery also initializes the Streams engine through `StreamFlowNet.onChunkSent`.
`tools/ecology/prepare_showcases.py --template-world <dedicated-probe-world>
--output <new-directory>` stages all 15 named worlds without copying existing
chunks or players. Generate their spawn chunks before installing the worlds;
verify the selected land biome, actual tree/soil output and physical river water
with the Streams probe's `surfaceAudit`, `ecologyAudit` and `streamsTopologyAudit`
options. Native river biome IDs are expected. The template must retain TD scale 2.
When generating via a dedicated server, set `gamemode=creative`: its properties
override the staged world's game mode when saving. Recheck `GameType` before installation.
The coarse model stride is 256 native pixels, or 512 game blocks at scale 2;
30 meters per native pixel converts physical altitude, not this horizontal stride.
Check exact
95-ID registry coverage, synthetic selection reachability (83 surface + 11 cave
IDs; `warm_river` stays reserved), negative-coordinate/tile
continuity, underground depth guards, resource references, and feature-order
cycles before testing new seeds in Minecraft. Synthetic checks do not establish
that every biome occurs in every seed or that its scenery looks correct.

The legacy table is `common/src/main/resources/terralith-biomes.tsv` (tab-separated).
Surface elevation thresholds and horizontal regions use physical terrain meters;
the 8192-meter regions are roughly 546 blocks wide at scale 2. Underground region
coordinates and cave elevation thresholds use Minecraft blocks. Low coastal land
hosts island-themed biomes; shallow water retains the underlying ocean biome
instead of being classified as `warm_river`. River biomes are assigned by Streams
in its generated channels, not inferred from coastal temperature, depth or slope.
The `warm_river` palette entry and its legacy underwater guards remain for stable
IDs. This changes new biome generation; existing saved chunks are not repaired.
The island proxy does not detect island connectivity or generate river channels.

Run the focused checks from the repository root (replace the JAR argument):

```text
python -B tools/test_terralith.py --jar "path/to/Terralith_1.21.1_v2.6.2_Neoforge.jar"
```

The runner validates the supplied Terralith JAR, a real JDK 21 and writable
workspace `.tmp` before compilation. It selects the local JDK automatically and
sets Python and Java temporary directories for every child process, avoiding
Windows Java forwarding shims and restricted system temporary directories.
Use `--java-home` for a specific JDK and `--vanilla` for a vanilla 1.21.1 client JAR
outside the default Gradle cache. This runs the standalone Java selector checks,
generator regression tests, and feature-order checks in both mod resource orders.
It needs no inference models. An actual game launch remains necessary to validate
NeoForge/Lithostitched hooks, terrain generation and appearance together.

The explorer's climate map still shows the original broad biome classification;
use in-game biome information and `/locate biome terralith:<name>` to inspect the
actual biome. Searches can be expensive because they request diffusion terrain.
Visual acceptance should cover coasts, dry/wet transitions, snowy mountains and
underground vegetation, at the intended world scale.

## Underground geology (optional deep worlds)

The default preset and Terralith compatibility preset use the original
`terrain_diffusion` noise settings and `terrain_diffusion_scale_N` dimensions:
the floor remains Y=-64, and custom underground geology/rivers are disabled.
This also selects the original ocean-depth curve; deep V2 ocean basins require
the expanded floor. World Scale still changes surface height and horizontal scale.
Existing deep worlds retain their saved settings; installing a new preset does
not shrink their dimensions or change their generated chunks.

The optional deep profile uses `underground_v2` noise settings and saved
`underground: true`, `underground_profile_version: 2`, with an
`underground_scale_N` dimension. Existing deep sources without the profile version
retain profile 1 and the unchanged `underground` settings. In deep worlds the TD
scale setting enlarges the added strata, faults, conduits, chambers and vein
shapes in all three axes. Coordinates are `x / scale`, `(y - 63) / scale` and
`z / scale`: sea level stays at 63. Fine mineral grains remain individual blocks.
The dimension bounds are symmetric about the boundary between Y=-1 and Y=0;
Minecraft requires 16-block alignment, hence the one-block difference below.

| TD scale | Minimum block Y | Maximum block Y |
| --- | ---: | ---: |
| 1 | -400 | 399 |
| 2 (default) | -736 | 735 |
| 3 | -1072 | 1071 |
| 4 | -1408 | 1407 |
| 5 | -1744 | 1743 |
| 6 | -1968 | 1967 |

The maximum noise span is -1968..1967. Minecraft 1.21.1 clamps it to the selected
dimension through `NoiseSettings.clampToHeightAccessor` and
`WorldGenerationContext`, as with the legacy TD generator. For a deep preset,
the creation screen selects the matching `underground_scale_N` dimension;
ordinary presets select `terrain_diffusion_scale_N`. The source binds `underground_scale` on world
load and serializes it in its biome-source codec; an existing deep world's scale
cannot be changed through the runtime scale setter. No worldgen worker reads or
mutates SavedData to obtain its scale.

The geology pass runs after native surface rules and before native carvers and
decoration. It changes only stone/deepslate, preserves at least the upper 24
blocks and basal bedrock, and excludes structure pieces plus support margins
from new cave carving. It does not fetch AI terrain or write neighboring chunks.

- Folded sedimentary packages include thin stone beds within carbonate rock,
  sandstone, deeper intrusive/volcanic units and deepslate basement. Dipping,
  warped faults displace strata and taper with depth; intrusive lenses cross beds.
- Curved, varying-width conduits widen and occur more often in carbonate rock.
  Jittered nodes route toward preferred directions, with merging branches,
  occasional secondary passages and dead ends instead of a rectangular mesh.
  Fracture zones encourage inclined connections between elevations. Chambers and
  rough elliptical cross-sections prevent a repeated straight pipe/shaft grid.
- Sparse mineralized sheets wind, branch and dip. Host-rock conditions filter the
  ores; incomplete mineral grains break up solid ore blobs. Vanilla/mod ore
  features still run where their replacement tags allow them.
- A smooth regional water table replaces the original fixed band above bedrock.
  It is independent of local hill height and world floor; it is an approximation,
  not a pressure/flow simulation or a connection to surface-river catchments.
- New bedrock uses bottom-relative anchors. Terralith cave biome regions use the
  same sea-level-anchored TD coordinates. Vanilla carvers and other mods' features
  retain their own dimensions; this does not rescale every external feature.

Legacy `terrain_diffusion` noise and dimension types remain unchanged. The
`underground` flag defaults to false for existing saves. Use a **new world** for
this experimental profile; replacing dimensions in an existing save leaves old
chunks with incompatible floors and geological patterns. The regenerated optional
Terralith pack supplies legacy, underground V1 and underground V2 surface rules.
Update that pack together with the mod when creating a V2 world: an older pack's
world preset can still select V1. The server rejects a saved source/profile and
noise-settings key mismatch before generation.

### Deep-world profile 2

Bathymetry now has a continuous shelf/slope/basin curve. Land elevations and the
first 200 model meters below sea level retain the exact legacy conversion;
deeper water scales with the chosen TD scale. Sea level remains Y=63. These are
conversion boundary heights, not a measured global ocean minimum (the highest
solid block can be one block lower).

| Raw model elevation | Legacy boundary Y | V2 boundary Y, scale 2 |
| --- | ---: | ---: |
| -1,000 m | 34 | -33 |
| -4,000 m | 2 | -177 |
| -10,000 m | -34 | -297 |
| -16,000 m and deeper | continues decreasing | -377 |

V2 caps ocean depth at `220 * scale` blocks below sea level, leaving underground
space above the existing dimension floor even at scale 6. V2's native fluid picker
uses lava only below the actual dimension floor plus eight blocks, so the ocean
stays water below vanilla's Y=-54 lava threshold. Both chunk filling and base-column
queries use the supplied height accessor; the shared noise settings' maximum span
is not the selected dimension floor. Legacy profiles keep the vanilla picker.
Its regional geology
selects sedimentary, carbonate, crystalline and old-basin rock sequences, with
warped contacts and intrusive lenses. Low-frequency cave potential varies
branching, dead ends, passage width and chambers. A regional water-table field
produces wet and dry cave zones; this is not a pressure or drainage simulation.
The local analytic column pass and bounded passage cache remain in use. Chunks
still generate their underground blocks before becoming FULL; no lazy excavation
or additional AI inference was introduced.

Conceptual references for V2 are
[TerraFirmaCraft's regional rock layers](https://github.com/TerraFirmaCraft/Documentation/blob/main/1.21.x/worldgen/world-preset.md),
[WorldEngine's separated terrain/climate fields](https://github.com/Mindwerks/worldengine),
and [Godot Voxel's cave generation](https://github.com/Zylann/godot_voxel/blob/master/doc/source/procedural_generation.md).
[ReTerraForged](https://github.com/Vladeezyy/reterraforged) informed the large-world
terrain comparison; [CubicChunks](https://github.com/OpenCubicChunks/CubicChunks)
was considered as an architectural comparison, not adopted as a dependency.
No external generator source or whole-world simulation was imported.

Run `python -B tools/geology/test_geology.py` for the original geology checks.
Pass `geology-v2` or `river-v3` to check the newer models and their saved-world
geometry fingerprints. The existing `test_geology_v2.py` and `test_river_v3.py`
commands also run these checks. `tools/geology/test_ocean_depth.py` exhaustively
checks all short model elevations at scales 1–6. Native
checks must use full generation, matching raw model files and fresh river caches.
Prepared fixtures with only model JSON metadata need the actual selected ONNX
models, including `decoder_model_fp16.onnx` when `inference.decoder_precision`
is `fp16`; hash copied models into the fixture manifest before launching.
Choose deep-ocean fixtures from raw model elevations, not just an ocean biome or
the minimum post-carver ocean-floor height: a hole below shallow coastal water can
otherwise masquerade as a deep ocean. The density audit records bounded raw/profile
samples alongside the actual saved floor for this reason.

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

Design references are [TerraFirmaCraft's veins](https://terrafirmacraft.github.io/Documentation/1.21.x/worldgen/features/veins/),
[GemPy's structural geology](https://docs.gempy.org/) and
[pyKasso's conduit networks](https://github.com/randlab/pyKasso). These are
conceptual references, not dependencies. The vanilla rock proxies and procedural
geometry are a gameplay approximation, not a reconstruction of surveyed geology.

### Subterranean streams

Default presets leave subterranean streams disabled. Optional V2 deep presets
can enable `underground_rivers` with `underground_river_version: 3`.
The river flag defaults to false; the version defaults to 1 when absent, so
existing saves retain their original geometry. Changing the preset does not
upgrade saved chunks or a saved biome source. Use a fresh disposable world to
evaluate version 3. Version 3 requires deep-world profile 2; saved river versions
1 and 2 retain profile 1. V3 samples regional rock and fractures to vary basin
occurrence, tributaries and route direction, with downhill head profiles and rare
karst terminal pools. Route radii are bounded before section shaping; the final
wet radius retains the `3.1 * (1 + 0.10 * (scale - 1))` physical-block cap.
The channel protections described below still apply.
Route distances and depth use the sea-level-anchored TD
scale, while channel width increases only 10% per additional scale step and
headroom stays in physical blocks. The pass runs
after native AIR carvers, preserves roof/floor margins and structure pieces,
and skips columns containing unknown mod blocks.

Version 2 uses a small collector with zero to three tributaries joining different
nodes. Discharge increases only downstream of a confluence. Geology influences
cubic route bends; gentle continuous head profiles replace repeated pool/drop
steps. Wet radii are capped at 3.1 blocks times the mild width multiplier;
rare carbonate terminal pools can be wider than their adjoining stream.
Narrow arched shoulders replace the
wide dry-bank tunnels. Cut-bank and exposed-bar margins vary over 0.35--2.6 physical blocks
before rasterization and arch closure, with opposite banks biased differently.
Their height varies independently; a
pure neighbor check retains just enough bank rock beside higher water steps
instead of forcing raised parallel walkways. The carver requires an existing solid bed, or cools a
wet channel's lava-contact layer into one block of obsidian. It never fills
old cave air with a tall foundation. Gravel/clay patches have no sinusoidal
repetition. These are local procedural conduits, not a connected aquifer model.

Successfully carved columns carry bounded chunk metadata through proto-to-full
promotion and NBT save/load. Server-side fluid current uses that saved identity
and a remaining solid bed, without requesting chunks. Skipped/unmarked columns
retain vanilla flow. This supplies native entity-pushing vectors; it is **not**
a volume-conserving water or groundwater-pressure solver. Water remains native
Minecraft source water, catchments end locally in storage/seepage ponds, and
there is no regional outlet routing, rainfall recharge or connection to surface
Streams rivers. Client/player prediction and extended live fluid behavior need
interactive testing; server item-pushing evidence does not establish those.
The installed Streams Reflowing 2.16.2 layer producer was inspected: its async,
cached layers cannot preserve TD's live removed-bed gate, and early empty layers
can remain cached when speculative prefetch is enabled. Version 2 therefore
keeps TD's marker-based current rather than registering approximate Streams
layers for columns that might not be carved.

Conceptual references, without copied code or runtime dependencies, include
[SimpleHydrology](https://github.com/weigert/SimpleHydrology) for discharge and
pool/run organization, [SoilMachine](https://github.com/weigert/SoilMachine) for
separating substrate and water, and [pyKasso](https://github.com/randlab/pyKasso)
for geology-aware conduit networks. The latter is useful for offline scientific
comparison, not a proposed Java dependency.

The section revision also draws on the [Voxel Tools cave-generation notes](https://voxel-tools.readthedocs.io/en/latest/procedural_generation/#caves-with-graph-generator):
rounded vertical envelopes and slowly varying local shape avoid extruding a
fixed 2D mask into vertical walls. TD implements its own bounded smooth fields
for left/right bank asymmetry, width, bed relief and roof relief; the water head
is still tied to the descending route. These are geometry heuristics, not
physical erosion. [Why Are Rivers So Complicated?](https://gist.github.com/alcatrazEscapee/8bd54572c8d3fe070d1ed92704dd6aed)
informs source/drain direction and accumulation: tributary sources now lie
upstream and oblique to the collector, join before its endpoint, and the
collector widens gradually downstream. No external source code or new runtime
dependency is included.

`python -B tools/geology/river_model_tools.py` checks deterministic geometry,
all six scale bounds, non-uphill paths, raster bank/current behavior and
confluence discharge, then exports labelled model diagrams. Prepare native
fixtures with `benchmark.py prepare --rivers` and a river-containing `--center`;
the usual `run_suite.py --underground-audit` then requires actual water/support,
downstream flow, FULL-chunk marker serialization, unmarked/removed-bed gating
and native item-pushing evidence. The flow audit needs its own temporary FULL
tickets: census tickets have already been removed, and `getChunkNow` returning
null there is not evidence of lost metadata. Keep injected holder interfaces
outside the configured `mixin` package; ordinary Java loads from that package
are rejected by Mixin. `render_rivers.py` reads saved region blocks
and the corresponding exported column CSV; its diagrams are not game screenshots.
For a fixture expected to contain an uninterrupted stream, prepare with
`--require-complete-river`; its `underground-river-complete.txt` marker requires actual water in every planned wet
column. Inspect `cooledBedColumns` and saved chunk markers as well: an earlier
scale-six pass met the minimum-water assertion while 51 lava-bed columns were
missing. `tools/geology/audit_saved_streams.py` reports the actual/planned
coverage and connectivity; final states alone do not prove pre-carve causation.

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

Run `python tools/geology/test_geology.py` for deterministic order, raw boundary,
scale equivalence, ore-host and capsule intersection checks. The pure-model atlas
is exported by `tools/geology/GeologyAtlas.java` and rendered by
`tools/geology/render_atlas.py`; its images are labelled as model samples, not
Minecraft screenshots. Inspect saved native chunks separately before accepting
the integrated result.

The performance budget remains **at most 2x** the legacy -64-floor FULL chunk
census at the same TD scale. Use fresh workspace fixtures and compare matching
seed, scale, ceiling, mods, settings, prefetch and initial caches:

```text
python tools/geology/benchmark.py prepare --target build/structure-density/depth-base --scale 2 --min-y -64
python tools/geology/benchmark.py prepare --target build/structure-density/depth-deep --scale 2 --min-y -736
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --prefetch 8 --underground-audit build/structure-density/depth-base build/structure-density/depth-deep
python tools/geology/benchmark.py compare --baseline build/structure-density/depth-base --candidate build/structure-density/depth-deep
```

Use `--java-home` for the installed Java 21 JDK when necessary. Repeat with new
fixture names and reverse launch order, and check scale six with floor -1968.
Changing fixture scale archives copied scale-bound river caches and retains the
same seed/enabled/version-10 natural-river profile at the requested scale; both
members of that pair start with fresh caches. A matching-scale pair starts with
identically copied caches. The helper copies/enables the compatibility pack,
records hashes and verifies actual stable inputs. Production depth profiles use
the actual shared noise settings without a benchmark-only span override.

At scale six, cold Streams river planning can exceed the probe's 300-second
chunk-future timeout before the census completes. That failed receipt is not a
geology timing. For a comparison with prepared river plans, finish the cache
preparation first, then copy the same completed river caches into both fresh
fixtures; never copy generated chunks. Keep cold-start planning cost separate.
An interrupted suite can leave its child server finishing a plan: inspect those
specific processes before launching another Gradle/server job.

`--underground-audit` times FULL generation. Ordinary structure census requests
STRUCTURE_STARTS and cannot measure underground cost. The post-census audit checks
bedrock, missing legacy shelves, contents and AI base-height fingerprints. Native
river/carver/decoration work can change finished heightmaps independently of the
AI base heights; finished decoration is not promised to be block-identical.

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

## Repeatable local validation

### 같은 조건의 측정을 다시 요청할 때

[공통 테스트 실행기](../실험자료/test-runner/README.md)에서 오프라인 검사를 먼저 진행합니다.
이 폴더에서 `python -X utf8 -B ../실험자료/test-runner/run.py chunks server --offline-only`로
청크·서버·구조물 실행기의 동작을 함께 확인합니다. 강 3.0.0 설치본과 이전 측정까지 확인하려면
`terrain --offline-only`를 사용합니다.

청크·벤치마크·강과 구조물 서버 실행기에서 `--plan`은 읽기 전용 조회이고
`--offline-only`는 게임을 차단합니다. `--force`는 이전 결과를 무시합니다.
구조물의 `run_fast_tests.py`는 변경된 검사만 실행하고 이전 결과를 다시 검사할 때도
원래 보고서와 로그의 내용을 대조합니다. 재접속과 지형 기록·재생은 전용 절차를 유지합니다.

### Biome fix iteration

For a broad pass use the [full biome checks](tools/realism/README.md#전체-바이옴을-다시-검사하기).
Keep the original failure and its control in the sample when adding sites
for previously unobserved biomes.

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
   [the iteration tools](tools/biome_iteration/README.md) to inspect the
   affected and control patches. When new chunks are needed, generate only
   those patches in a disposable fixture first. A saved map can reject a bad
   candidate, but cannot establish scene quality, feature authorship or the
   result of a new JAR that has not generated those chunks. Streams can be
   omitted here for a demonstrated non-river rule; keep it for river mouths,
   river bank/bed replacement and unknown writers. Record any ablation.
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
   still uses the [validated installer](#builds-and-installation).

Reuse a passing **local** check only when its implementation, inputs and
dependencies are unchanged. A changed generation rule or changed diagnostic
does not inherit an earlier release receipt. Measure improvement by time to
first useful feedback, number of full launches per accepted fix, and whether
known failures and healthy controls are still distinguished. Faster wall time
alone does not establish equivalent quality.

### Offline checks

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

For an air-height sample, run `python -B tools/geology/verify_noise_ceiling.py WORLD
--noise-settings SETTINGS.json --dimension-type TYPE.json --padding 0` on a native
Streams surface audit. Supply the active registry files for that world's Overworld.
The tool compares its per-chunk bound from vanilla's base-height query with saved
blocks after decoration. A runtime noise-fill cutoff requires separate measurements
at the NOISE stage.

Run only the relevant independent checks, with one launcher owning their output
directories. For example:

```text
python tools/structure_placement/run_fast_tests.py --list
python tools/structure_placement/run_fast_tests.py --jobs 4 --only placement village component config
python tools/structure_placement/run_fast_tests.py --only preflight --streams-jar "path/to/Streams.jar"
```

If a restricted Windows session rejects temporary-file creation or atomic moves,
use a dedicated writable directory under `build` for Java's `java.io.tmpdir`
or Python's `tempfile.tempdir`, then rerun the failed checks. A partial PASS
before an `AccessDeniedException` is not a successful suite.

The audited task list also includes `basic-villages` and `moss`. Each check runs in
its existing isolated output directory; logs and a new ordered `report.json` are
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
| Native structure-height sharing | `height-cache` |
| Natural floor support repair | `foundation-support placement component` |
| Deep-water structure site admission | `structure-site` |
| Basic-village template/pool generation | `basic-villages component village` |
| Moss processor geometry | `moss` |
| Streams structure preflight | `preflight` with `--streams-jar` |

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

### Fixtures and reproductions

Reproduce a reported mod interaction with the installed mod set, world settings
and cache policy before reducing the fixture. A clean sample without a reproduced
baseline or exercised repair is observation, not fix verification. Streams
launchers check the patched runtime target; a vanilla compile JAR cannot establish
NeoForge injection compatibility. For apparent grids or texture regressions,
distinguish placement from rendering using saved coordinates, actual plant/support
blocks and generation order before replacing models.

Default to dedicated workspace fixtures. If the user requests same-instance
testing, use a separately named copied world inside that instance, never the
original player save. The density runner below requires its workspace layout.

Prepared density fixtures must be real directories directly under
`build/structure-density/<name>`, containing `server.properties`, `eula.txt`, the
required mods/config/models, and matching world metadata. No player-save paths,
symlinks or junctions are accepted. Use the fixture requirements in the structure
placement section; the runner does not create worlds or infer missing settings.
Before reusing a historical fixture, compare its current mod files with its
successful input manifest. Preparation hashes files that still exist; it cannot
restore removed dependencies. An emptied mod directory can copy successfully but
fail world loading with a missing Terralith biome before the probe starts.

A fixture containing `archived-model-inputs.json` has archived model inputs.
Suite launchers and fixture preparation refuse it until restoration completes.
Follow the marker's `restore_command` from the repository root; the restore tool
copies SHA-256-verified models, refuses changed destination files, and removes
the marker only after verification. Keep the referenced cleanup plan, restore
script and `retained-models/` directory together. Worlds, configuration and
diagnostic receipts remain in the fixture; restored runs may need to regenerate
ONNX caches, so re-establish the cache policy before timing comparisons.

Prepare a fresh-chunk copy from an existing **workspace diagnostic fixture**:

```text
python tools/structure_placement/prepare_fixture.py --source build/<source-fixture> --target build/structure-density/trial --center 108,20 --radius 40
```

This copies mods, config, models, known probe controls, world metadata, world
datapacks and any existing river cache. Enabled fixture datapacks must accompany
`level.dat`; otherwise a controlled support fixture can silently produce zero
starts. It requires `world/level.dat` and canonical
`level-name=world`; it never copies generated chunks or the saved structure index.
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

### Probe input storage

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
python -B tools/runtime_inputs.py archive-idle build/streams-probe/trial
python -B tools/runtime_inputs.py restore build/streams-probe/trial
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

Successful density and Streams suites automatically manage their model inputs.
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

### Probe execution and evidence

```text
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --prefetch 8 build/structure-density/before build/structure-density/after
python tools/structure_placement/run_suite.py --gradle-user-home .gradle --shore-audit --verify-support build/structure-density/trial
python tools/streams_probe/run_suite.py --gradle-user-home .gradle prepared-before prepared-after
```

These runners serialize Gradle/CUDA launches under one repository lock. They pass
the inspected NeoForge 21.1.249/CUDA/offline arguments directly, stream logs to each
run's `launcher-output.txt`, and atomically publish `suite-status.json` in its build
family. A successful run needs process exit zero **and** a fresh successful density
JSON or Streams completion receipt. Stale/malformed/missing receipts fail the suite.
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

### Density measurements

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

### Builds and installation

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
stop the child. Streams probes also freeze their diagnostic Java, resources,
init script and Python tools; changed inputs invalidate the result and are
rechecked at build/install. Production sources or the manifest changing during a run make it fail. This
is provenance, not a claim that the fixture covers the complete installed modpack.

For an installable build, pass `--validation <fixture>/validation-evidence.json`
and `--biome-review <player-approved-review.json>` to `tools/build_neoforge.py`,
repeating `--validation` for all reviewed required runs.
Stale source/result evidence stops before Gradle. After a successful build, the
tool checks again and writes `<mod.jar>.validation.json` beside the JAR, binding
its exact hash to those results. A build without this option is still available
for development, but has no validated-install permission.

### Offline simulation review

새 시드로 바로 실험하려면 `python -X utf8 -B tools/realism/sim/studio.py`를 실행하고 이 PC에서 출력된 주소를 연다. [새 시드 실험실](tools/realism/README.md#새-시드로-만들기)에서 게임 없이 시드·좌표를 바꿔 지형을 계산하고 지표·지하·식생을 3D로 비교한다. 강·호수는 선택 사항이다. 실제 블록과 모드 연동은 별도로 확인한다.

지형·블록·식물을 바꾸면 **3D 블록 시뮬레이션 링크를 먼저 전달한다.** 새 설정도 같은 방식으로 비교한다. 프로젝트 루트에서 아래 명령을 실행하고 출력된 `review.html`을 연다. 이 명령은 저장한 시험 자료를 사용하며 게임을 실행하거나 사진을 찍지 않는다.

```powershell
python -X utf8 -B tools/realism/compare/run.py
```

기본 비교는 독립형 **설정 5 → 6**이다. 호수와 강 끝을 함께 조사했으면 두 물길도 전환할 수 있다. 마우스로 끌어 돌리고 휠로 확대한 뒤 스페이스를 눌러 같은 자리에서 전후를 바꾼다. 화면의 설정 번호와 비교할 변경이 일치하는지 확인한다. 이전 설정 3 → 4와 4 → 5는 [시험 폴더를 직접 지정](tools/realism/README.md#독립형을-빠르게-확인하기)한다. 평면 지도와 단면도는 필요할 때 덧붙인다.

이전 기후·숲 실험은 위 명령 뒤에 `simulate --climate`를 붙여 선택한다. 지면을 누르면 다른 지역의 같은 Y에서 기온과 예상 눈 덮임을 비교할 수 있다. 두 화면의 실험 기록인 `experiment.json`은 설치 승인에 사용할 수 없다. 실행 중 모드 충돌, 저장과 재시작, 셰이더 동작은 각 검사로 확인한다.

기후 변경 전 독립형의 겨울 숲 보정만 아래 절차로 외관 판정을 기록할 수 있다. `$review`는 출력된 `review.json` 경로다. 첫 명령은 자료 확인용이다. 두 번째는 플레이어가 모형을 보고 **명시적으로 승인한 경우에만** 동일한 소스로 만든 개발용 JAR과 그 빌드 기록, 실제 답변을 사용한다.

```powershell
python -X utf8 -B tools/biome_review/simulation.py check $review
python -X utf8 -B tools/biome_review/simulation.py approve $review --jar $jar --reply $playerReply
```

이때 생성한 `player-simulation-review.json`을 `--biome-review`에 전달한다. 초안은 승인 기록으로 사용할 수 없다. 설치에 필요한 별도 `--validation`과 등록된 복수 설정 검사, 번역 전용 빌드 절차는 유지한다. 게임에서만 보이는 효과나 플레이어가 요청한 사진은 다음 절차를 쓴다.

### Player photo review

The player makes the visual release decision. For a focused change needing native photos, photograph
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

### Independent biome realism review

This section documents the earlier AI review workflow and historical receipts.
Use the applicable player review workflow above for new decisions. For a translation-only release, keep a separate copy of
the directly reviewed baseline JAR and its original review evidence. In place of
`--biome-review`, pass `--biome-review-baseline BASELINE_REVIEW.json` and
`--biome-review-baseline-jar BASELINE.jar` along with the candidate's normal
`--validation` evidence. Build and install both verify the original review and
compare JAR contents. A code, terrain, or other non-translation change still
needs a new review. The baseline JAR must remain available after the build;
do not point to the candidate's output filename. Other release checks still
apply. Keep the baseline copy with the review evidence, outside the live mods
and rotating backup directories.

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

Package and independently review the successful native run:

```powershell
python -B tools/biome_review/bundle.py --fixture FIXTURE --output build/biome-bundle-NAME
python -B tools/biome_review/runner.py --bundle build/biome-bundle-NAME/bundle.json --output build/biome-review-NAME
```

For a saved shore report with a frozen `reviewScope`, measure the new native
save against the original baseline bundle's fixed windows before packaging:
`python -B tools/biome_iteration/shore_check.py FIXTURE BASELINE_BUNDLE CANDIDATE_FACTS`.
Supply `--scope-facts CANDIDATE_FACTS` to `bundle.py`. Reuse the same baseline
facts for both rounds. Report an out-of-scope regression only when the candidate
image and a changed measurement at that same site support it. Keep other
observations as advice; request missing evidence separately from a product fix.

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

For Streams 2.17.3, run the [settled river check](tools/streams_probe/README.md)
when noise, elevation, drainage, water, riverbeds, banks or other inputs that
can affect rivers change. Builds and installs reuse a verified result for the
same river inputs and Streams JAR across changes such as above-water plant
placement, biome colors and translations. A missing or invalid baseline also
requires a fresh check. The current build still needs its own successful
`--validation` evidence and applicable player review.

Use `tools/memory_probe/disk_libraries.py RECEIPT LIBRARY MOD --install-mods DIR`
for local disk-library updates. Under the shared lock it checks the validation
sidecar, current sources, original result hashes and ONNX pairing before creating
destination files. Keep the original fixture evidence available until installation;
a rerun replacing that evidence invalidates the older build. Earlier runs have no
such receipts and are not retroactively certified. Manual file copies and the
separate initial memory-package migration are outside this update guard. Which
tests are required, runtime/modpack coverage, measurement semantics and visual
acceptance still require review; one successful probe does not prove all of them.

#### JAR backup retention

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

### Terrain replay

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
tiles. It is **not** fresh terrain inference or classifier validation. Default
invocations still run the full pipeline; `--shore-audit` refuses replay. Use full
validation for terrain, biome, river or inference changes and final integration.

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

The Python manifest and binary codec checks are also independent of Minecraft:

```text
python -m unittest tools.structure_placement.test_terrain_snapshot
python tools/structure_placement/run_terrain_replay_tests.py
```

### Launcher regression checks

The runner contracts and telemetry can be checked without starting Minecraft:

```text
python -m unittest tools.test_probe_suite tools.structure_placement.test_run_fast_tests
python -B -m unittest tools.test_probe_storage tools.test_probe_storage_integration tools.test_probe_storage_safety
python -m unittest tools.structure_placement.test_java_test_support
python -m unittest tools.structure_placement.test_prepare_fixture
python tools/structure_placement/run_density_telemetry_tests.py
```

### Local C-drive cache cleanup (2026-11-13)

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
