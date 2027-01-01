# 월드 생성과 바이옴

[처음으로](../README.md) · [검사](validation.md) · [빌드와 설치](build.md)

명령은 저장소 최상위 폴더에서 실행합니다.

[강](../tools/orogeny/README.md) · [Terralith](#terralith-compatibility-1211) · [습지](#습지와-지표) · [식생](#식생과-기후) · [입력 지도](#지형과-기후-입력-지도) · [지하](geology.md)

지형 모델이 높이와 기후 변수 네 가지를 계산합니다. [바이옴 분류 코드](../common/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline/BiomeClassifier.java)와 생태계 규칙이 이 값으로 지역을 고릅니다.
월드에 저장한 배율과 바이옴 설정은 업데이트 후에도 유지됩니다.

## 기존 월드의 강

새 월드의 내장 강 설정과 검사 방법은 [Orogeny 6판](../tools/orogeny/README.md)에 있습니다.
이전 월드의 강 데이터는 다른 월드로 옮기거나 임의로 지우지 마세요.

| 저장된 방식 | 이어서 플레이할 때 |
| --- | --- |
| Orogeny 1~5판 | 저장 당시의 TD 버전과 모드를 유지합니다. |
| Streams Reflowing 2.x | 저장된 강 버전을 지원하는 당시 모드 구성을 사용합니다. [버전별 기록](../tools/streams_probe/profiles.md)에서 확인하세요. |
| Streams 3 미리보기 | [3판 설정 기록](../compat/streams/README.md)을 따릅니다. 2.x용 설정은 호환되지 않습니다. |
| 유한 영역 강 미리보기 | [실험용 월드 안내](../tools/river_planner/README.md)에 따라 월드와 지형 계산 파일을 함께 보관합니다. |

## Terralith compatibility (1.21.1)

Ocean, gravel coast and steep rock retain selected Terralith
biomes; underground biomes retain the depth-based Terralith selector. The legacy
mode still represents all 95 Terralith IDs. The natural land palette intentionally
omits fantasy biomes. Terralith density functions are not applied.

Use the matching Minecraft 1.21.1 loader builds of Terrain Diffusion, Terralith
2.6.2, and Lithostitched (Terralith requires at least 1.7.7).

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

### 지역별 바이옴 선택

Terrain Diffusion applies regional selection to newly generated terrain in existing
and new TD worlds. Eligible temperate forest, meadow and rainforest regions can
select seasonal forest, lavender field or redwood forest when Biomes O’ Plenty
provides those entries. Regions Unexplored can supply maple forest. The
`terrain-diffusion-mc:regional_overlay` biome tag controls the optional entries.
The surface pass consults the installed mod's registered floor rule in those
biomes. TD’s climate, soil and vegetation features run in their usual generation
stages. Showcase presets retain their designated biome.

New bundled TD presets save `biome_profile: 2` in the overworld biome source.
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

## 습지와 지표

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
[spatial audit procedure](../tools/chunk_profile/README.md#wetland-spatial-audit).
These grids require quality review and measure local habitat distribution, not
rendered scenery or global biome frequency.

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

The pictured `structory:swamp_ruin` uses native beard terrain adaptation outside
its fixed stone templates. TD worlds now exclude that structure's native beard
from `StructureBeardifierMixin`, removing the broad artificial terrain halo while
preserving its templates. Ordinary worlds and other native structures retain their
existing adaptation. Validate actual template support and the surrounding terrain
in a fresh fixture; removing beard does not rewrite already-generated chunks.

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
먼저 `--only instance-compat`으로 확인합니다. 이전 강 모드를 쓰던 환경에서는
`--wetland-compat-audit`로 바이옴과 실제 생성 결과를 확인했습니다. Explicit `--wetland-structure-target ID@CHUNK_X,CHUNK_Z` additionally
requires a native start and piece NBT round-trip; eligibility alone is not proof
that every structure was physically generated.

In natural TD overworlds, tree ground decoration preserves existing ground under
water. Terralith's grass-producing `AlterGroundDecorator` can otherwise repaint
Streams' completed mud bed as grass. The guard is limited to that decorator's
ground write; dry ground decoration, trees, water and channel geometry retain
their existing handling. This affects new generation, not already saved chunks.

## 식생과 기후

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
Streams 2.17.1's direct seagrass writer is included in this policy.
The retained exposure field survives ecology crop/eviction and diagnostic terrain
replay; binary terrain snapshots are now v2 and old snapshots must be re-recorded.

Ecology IDs now include `snowy_boreal_forest`, `temperate_rainforest`,
`montane_forest` and `steppe` under `terrain-diffusion-mc:ecology/`. These are real
regional biome labels, available to `/locate biome`, not aliases. Elevation,
temperature and moisture select the subdivisions; the existing continuous cover
and surface fields still control transitions. Existing saved chunks retain their
biomes, so the new identities appear in newly generated terrain.

### 풀과 나무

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

In newly generated TD forests, tree forms vary by stand age while the original
tree placement probability stays the same. Low spruce crowns vary in height
and direction. Leaf shade helps choose groundcover. Suitable sites can also
hold saplings, snags and mossy fallen logs. The client blends grass and foliage
colours between neighbouring land biomes, including in existing chunks.

### 눈과 결빙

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

## 수생 식물과 다른 모드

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

### Hybrid Aquatic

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

### 켈프와 수초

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

### Terrain Slabs와 Landmarks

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

## 호환 팩 관리와 생태계 검사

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

### 바이옴 리소스 생성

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

### 오프라인 검사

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

## 지형과 기후 입력 지도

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

## 실험용 월드 옵션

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
