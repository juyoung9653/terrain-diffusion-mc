# 지하 지형과 지하수

[처음으로](../README.md) · [검사](validation.md) · [빌드와 설치](build.md)

명령은 저장소 최상위 폴더에서 실행합니다.

기본 월드의 바닥은 Y=-64입니다. 더 깊은 지형은 월드를 만들 때 선택합니다.
[2판 지형](#deep-world-profile-2) · [지하수](#subterranean-streams) · [검사 방법](#지하-생성-검사) · [이전 측정값](history.md#지하-지형과-물길)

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

## 지하 생성 검사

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
