# 구조물과 마을

[처음으로](../README.md) · [검사](validation.md) · [빌드와 설치](build.md)

명령은 저장소 최상위 폴더에서 실행합니다.

[마을 분포](#마을-분포) · [지형과 기초](#지형과-기초) · [모드 호환](#모드-호환) · [위치 검색](#위치-검색)

## TD structure placement

사막 마을끼리는 기본적으로 두 마을의 수평 외곽 사이에 최소 1,000칸을 둡니다.
설정한 거리가 더 크면 그 값을 따릅니다. 실제로 선택한 마을의 이름에
`desert`가 한 단어로 들어가는지 확인합니다. 평원 마을이나 사막 사원,
Cataclysm의 점령된 마을은 기존 거리 규칙을 따릅니다. 새로 생성할 때는
저장된 마을도 고려하며, 이미 생성된 마을은 이동하지 않습니다.

자연 바이옴 월드에서 마을과 대부분의 구조물은 땅의 재질을 정한 뒤에 놓입니다.
이때 구조물 예정 범위 안에서도 위가 비고 아래가 단단한 자연 지면의 맨 윗칸은
주변과 같은 규칙으로 칠합니다. 사막 길의 모퉁이에도 모래가 깔립니다.
먼저 놓인 구조물은 위치를 확인할 수 있는 조각의 빈 곳만 허용합니다.
위치가 불확실한 조각, 물, 식물, 기초는 보호합니다.

다른 모드도 공통 구조물 템플릿을 쓰면 지표를 덮는 일반 흙이나 모래 대신
그 자리에 있던 자연 블록을 남깁니다. 단단한 지표 바로 위 한 칸을 메울 때는
아래 재질을 씁니다. 길 조각 자체와 농지, 건축재나 장치가 있는 기둥,
지하 재료는 유지합니다. 모드가 템플릿을 거치지 않고 직접 놓는 블록은
이 교체 규칙의 영향을 받지 않습니다. 이미 만들어진 청크는 다시 칠하지 않습니다.

### 거리와 설정 우선순위

`config/terrain-diffusion-structure-distances.json`에서 같은 종류끼리의 최소 거리를
칸 단위로 정합니다. 파일이 없으면 월드를 열 때 사막 마을 1,000칸과 빈 목록으로
만듭니다. 아래 예시는 사막 사원끼리만 800칸을 추가로 지정합니다.

```json
{
  "version": 1,
  "desertVillageGapBlocks": 1000,
  "sameIdGapBlocks": { "minecraft:desert_pyramid": 800 }
}
```

- `sameIdGapBlocks`는 구조물 ID가 같은 두 곳에만 적용됩니다. 사막 사원과 마을 사이에는 사원의 800칸을 적용하지 않습니다.
- `desertVillageGapBlocks`는 ID가 다른 사막 마을 사이에도 적용됩니다.
- 두 설정은 0~4,096의 정수입니다. 0은 해당 제한을 끕니다. 기존 `minGapBlocks`를 포함해 해당하는 값 중 가장 큰 값을 씁니다.
- 월드를 다시 열면 새로 생성할 구조물에 적용됩니다. 이미 생성된 구조물은 그대로 둡니다. 잘못된 ID 형식이나 범위를 벗어난 값은 파일을 고쳐야 월드를 열 수 있습니다.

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

## 마을 분포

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
Explicit version-1 configurations retain their original grid.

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

### 탐험 경로에서 반복 비교하기

JDK 21과 기존 Gradle의 Gson을 사용합니다. `--config-dir`에는 두 설정 파일이
있는 폴더를 지정합니다. 없는 파일은 임시 폴더에서 기본값으로 채웁니다.

```powershell
python -B tools/structure_placement/compare_structure_routes.py --config-dir build/structure-density/gap-jan01-a/config
```

`build/structure-placement/route-comparison.json`에 기존 방식과 여러 종류의
구조물 간격을 조절하고 경로별 반복을 줄이는 실험 방식의 결과를 씁니다.
게임 배치는 바꾸지 않습니다.

- 시드 1~12에서 각각 8,192×8,192칸을 비교합니다. 마을은 2번 방식의 336칸 격자와 후보 9곳, 기본 마을 비중 70%를 씁니다. 사막 사원·이글루·늪지 오두막은 기본 32청크 격자를 쓰고, 실험에서만 같은 격자 안의 대체 위치를 허용합니다.
- 바이옴, 지형 적합성, 구조물 크기는 가정한 값입니다. 두 방식에 같은 최소 거리와 실제 배치 경쟁 규칙을 적용합니다.
- 동서남북 경로를 64칸 간격으로 두고 좌우 256칸 안에서 1,536칸 이내에 연달아 보이는 두 구조물을 셉니다. 평가 경로는 배치에 사용한 경로에서 32칸 옮깁니다. ID가 같으면 반복, 같은 바이옴의 서로 다른 두 마을이면 유사로 셉니다.
- `postHocMatchedThinning`은 생성 결과를 시드별·ID별로 더 적은 쪽의 개수에 맞춰 8번씩 무작위로 추린 보조 비교입니다. 실제 생성 밀도와 반복률은 `baseline`과 `hybrid`에 있습니다.

### 절대좌표 방식으로 계산 범위와 조회 순서 검사하기

아래 실험은 4+5+1 방식에 기하학적 패턴 감점을 적용합니다. 13종을 대상으로
가상 바이옴과 구조물 크기를 사용합니다. 실제 청크를 만들거나 게임 설정을
바꾸지 않습니다. JDK 21을 사용하고 `--config-dir`에 검사할 설정 폴더를 지정합니다.

```powershell
python -B tools/structure_placement/compare_absolute_structures.py --config-dir build/structure-density/gap-jan01-a/config --checks
```

- 시드와 절대 청크 좌표로 만든 노이즈 봉우리마다 독립적으로 후보를 뽑습니다.
  가까운 후보끼리 한 번 밀어낸 후, 같은 구조물이 줄이나 사각형을 이루면
  다른 자리를 검토합니다. 모든 이동 제안은 이동 전의 같은 좌표를 참조합니다.
  여러 후보가 같은 자리로 이동하려 하면 모두 원래 자리로 돌아갑니다.
- 요청 범위 바깥에서 영향을 줄 수 있는 후보도 함께 계산합니다. 최종 거리는
  청크 위치를 확정한 뒤 외곽 기준으로 검사합니다. 한 지역은 128×128청크입니다.
  저장할 지역 수는 호출할 때 정하며, 미리 계산할 때는 호출자가 지정한 실행기를 씁니다.
- 기본 확률은 시드 201~216에서 사막 사원, 이글루, 늪지 오두막, 마을의
  기존 생성 수에 맞췄습니다. 이 순서대로 `--rates`에 0~1 사이의 네 값을
  주면 다른 밀도도 시험할 수 있습니다. 설정을 바꾸면 실제 생성 수가 달라집니다.
- 기본 검사는 시드 1~72에서 가로세로 16,384칸 전체와 별도로 계산한 중앙
  1,024칸의 결과를 대조합니다. `--checks`를 붙이면 처음 두 시드에서 음수·먼 좌표,
  나눠 계산한 영역의 경계, 4,096칸 거리 설정, 동시 요청, 저장 결과 제거 후 재계산,
  정방향·역방향·무작위 청크 조회도 검사합니다.
- 결과 파일은 `build/structure-placement/absolute.json`입니다. `centralMatches`는
  중앙에 있는 구조물 수, `emptyCentralWindows`는 중앙에 구조물이 없는 시드 수입니다.
  `ms`는 전체 영역의 좌표를 저장된 결과 없이 계산한 밀리초입니다.
  실제 지형 생성과 구조물 조립 시간은 포함하지 않습니다.

### 배율에 따른 후보 간격

The `terrain-diffusion-mc:scale_spacing` structure-set tag includes vanilla
igloos and swamp huts. TD multiplies the vanilla spacing and separation by
`sqrt(world scale / 2)`, rounding to whole chunks. The first load with this
feature records the spacing scale in the world's TD settings. This keeps the
structure grid stable through later terrain-scale changes. Only exact native
random-spread placements qualify. A datapack can replace the tag to choose the
eligible sets.

### 배치 우선순위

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

## 지형과 기초

새 월드에서는 고대 도시, Better Mineshafts의 폐광 13종, Moog’s 요새,
Villages Unbound 정글 마을, Terralith 사막 요새 마을의 기본 배치 반경이
135칸입니다. 시작 청크에서 사방 8청크 안에 들어가는 범위입니다.
전역·모드·개별 반경을 직접 설정했다면 그 값을 우선합니다. 기존 월드에
기록된 반경과 구조물 사이의 최소 거리, 경사 및 기초 검사는 그대로 둡니다.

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

지형 보정 규칙 10부터 건물 기초 바로 옆 한 칸은 모서리까지 바닥과 높이를
맞춥니다. 기본 설정에서 오르막은 세 칸째부터 한 칸 높아질 수 있고,
내리막은 두 칸째부터 한 칸 낮아질 수 있습니다. 그 뒤로는 두 칸마다
한 칸씩 높이 차이를 허용합니다. 원래 평지인 곳에는 계단을 만들지 않습니다.

Terrain Slabs가 낮은 쪽에 반블록을 놓으면 오르막과 내리막 모두 두 칸째에서
반 칸 높이로 이어집니다. TD는 첫 한 칸에 지형 반블록이 생기는 것을 막고,
나머지 반블록은 Terrain Slabs의 재질과 배치 설정에 맡깁니다.
이미 시작점이 저장된 구조물은 당시 규칙을 유지합니다.

지형 정책 7부터 바닥의 흙·모래 한 칸과 그 위의
빈 공간만 있는 열이 조각 바깥으로 이어지면 그 지면은 기초에서 뺍니다.
조각을 놓을 때도 같은 열의 흙과 공기로 언덕을 덮어쓰지 않습니다.
벽 안쪽의 바닥, 길, 농지, 장치, 다른 재료가 섞인 열과 위치를 바꿀 수 있는
처리기가 붙은 조각은 기존 판정을 유지합니다. 이 규칙은 지상 기초 보정을
받는 고정 조각 중 템플릿과 바닥 높이를 확인한 경우에만 적용합니다.

연결점이 없고 다른 조각과 떨어진 건물은 조립한 뒤 실제 기초 아래 높이의
중앙값을 기준으로 깎고 메우는 양을 줄입니다. 높이를 바꾼 뒤에도 두 칸당
한 칸의 경사, 기초 지지와 높이 제한을 확인합니다. 실패하면 원래 높이와
다른 위치를 시도하고, 끝까지 맞지 않으면 그 후보를 포기합니다.
저장된 높이는 다시 조정하지 않습니다. 이전 정책 1~6은 기존 방식을 유지합니다.

마법사 탑에서 방해석 위의 잔디 블록을 방해석으로 바꾸는 규칙은 블록의
위치와 빈 공간을 바꾸지 않습니다. 실제 처리 규칙을 확인한 경우에는 탑 안의
몹 자리와 벽이 겹치는지 블록별로 검사합니다. 벽을 지우는 자리는 거절합니다.

마을에서 흩뿌린 식물이 장식 단계의 쓰기 범위를 벗어나면 TD 식물 검사에서
해당 시도를 거절합니다. 범위 안의 가장자리에서 바이옴을 읽을 때 옆 청크의
자료가 아직 없다면 같은 시드의 생성기에서 필요한 바이옴만 계산합니다.

정책 6부터 Moog’s Structure Lib 4.1.1에서
확인된 MMV 주민 자리 중 고정된 빈 공간에만 기초를 요구하지 않습니다.
벽을 지우는 공기 블록은 여전히 충돌로 판정합니다. 기존 정책 5의 기초
계산은 그대로 재현합니다.

For audited rigid template contact
masks of at least 16 columns, a candidate is rejected if more than half of a
piece's actual contacts need two or more blocks of cutting/filling. The existing
local retry sequence then tries another layout/site. Small decorations, paths
and unaudited whole-box fallbacks are not scored this way. This favors land that
already fits each building over broad raised platforms; it can reduce accepted
structures on difficult terrain. The rounded contour may extend two cells beyond
the nominal axis-aligned radius, and two additional untouched cells are sampled
to validate its join to the surrounding terrain. Saved policies 1–4 retain their
existing planning behavior.

### 저장된 지형 정책

As in policy 4, after native placement, audited rigid,
unprocessed `SinglePoolElement` templates may repair up to `maxFillBlocks` of AIR
or dry replaceable ground plants
immediately under their actual bottom-layer soil. Repairs require an accepted TD
foundation column, an unchanged template soil state and two natural footing blocks;
they never replace fluids, other materials or another component's interior. Roofs,
terrain-matching roads, legacy templates and saved policies 1–3 are unchanged.
This addresses shallow voids below soil platforms without raising arbitrary terrain
or retroactively repairing saved structures.

Saved terrain policies 3–9 use the same integer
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
For the covered shaft under a zombie village, a state-only parent processor
cannot move the parent into the shaft. Require aligned template origins and
disjoint vertical ranges before accepting that pair.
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
Vanilla and Zen's ruined-portal variants default to `2.0`, retaining about 25% of
their candidates and therefore doubling their typical generation distance. An
explicit per-structure `spacingMultiplier` overrides this default.

### 지원하는 배치 방식

Distance arbitration covers registered structures using standard random-spread or
concentric-ring placement, plus the inspected Cataclysm random-spread and YUNG
desert temple, jungle temple and stronghold subclasses. Raw reservations use their
seed-based grid origins; native biome, ring and exclusion checks still gate actual
generation. Placement preflight normally requires vanilla predicates whose
exclusion targets are also audited. The inspected
YUNG API 5.1.9 jigsaw assembler and Better Mineshafts 5.1.1 assembler are admitted only
when their audited class resources match the expected hashes; updates fall back to
conservative handling. The same check covers Better Archeology 1.3.9,
Better Dungeons 5.1.4 spider dungeons and MMR 1.2.1 with Moog’s Structure Lib
4.1.1. Moog's distance from the world origin also applies to reservations.
Two Cataclysm sets (abandoned and desert structures) can discard impossible
vanilla jigsaw layouts without running a recursive placement search. Their
native placement restrictions still apply at generation.
Strongholds and other custom generators retain conservative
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

## 모드 호환

### 바닐라 원형과 개조형

바닐라 원형도 생성 후보에 남깁니다. Zen’s 1.21.1 모드가 같은 이름의 건물이나
조각을 바꾸면 원래 파일과 개조 파일을 따로 읽습니다. 고대 도시, 엔드 도시,
폐광, 네더 화석, 해저 신전, 약탈자 전초기지, 무너진 차원문, 시련의 회당,
마을, 삼림 대저택이 대상입니다. 설치한 모드의 파일만 사용합니다.
새 후보도 같은 구조물 묶음의 간격과 바이옴 검사를 받습니다.
이미 생성된 청크는 다시 만들지 않습니다.

마을은 기존 기본·특색 마을 추첨을 유지합니다. 기본 마을 비율이 70%라면
두 그룹을 모두 지을 수 있는 곳에서 특색 마을은 30%입니다.
Zen’s 마을은 특색 마을에 들어갑니다. Zen’s 마을과 시련의 회당은
해당 설계를 뽑을 때만 전용 조각을 씁니다.

설치된 TD Family Order의 구조물 묶음에서는 모드 구분 없이 설계별로
소형 4, 중형 2, 대형 1의 가중치를 줍니다. 크기는 설계별로 지정합니다.
예를 들어 Epic의 소형 이글루와 대형 이글루는 따로 뽑고, 같은 난파선의
해변·바다 배치나 같은 폐광의 목재 차이는 함께 뽑습니다.
바닐라 보너스는 없습니다. 네더 요새와 보루를 나누는 기존 추첨은 유지합니다.
리바이어던 화석은 일반 화석과 별도 간격을 씁니다.
YUNG’s 마녀 오두막의 작은 집·큰 집·쌍둥이 집과 Zen’s 지상 차원문은
각각 소형·중형·대형을 합친 가중치 7을 받고
안에서 4대 2대 1로 나눕니다. 실제 생성 수는 바이옴, 경사, 주변 건물과의
거리 및 다음 후보로 넘어가는 횟수에 따라 달라집니다.

지상 건물은 지면을 깎거나 메울 수 있는 한도를 지킵니다. 지하 기초와
지붕 위의 탑에는 별도 지표를 만들지 않습니다. 해저 신전은 전체 바닥의
수심을 검사합니다. 동굴과 바다, 엔드, 네더 구조물은 각자의 높이 규칙을 씁니다.

### Towns and Towers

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

### 다른 단계에서 생성되는 지상 건물

지형 보정 규칙 8부터 새 구조물은 원본 모드의 생성 순서를 유지하면서
Towns and Towers의 마을·전초기지(`FLUID_SPRINGS`)와 Structory의 지상
유적(`RAW_GENERATION`)도 자동으로 검사합니다. 두 단계에서 표준 직소
구조물이 지표 높이에 추가 높이 없이 놓이고, 지면을 잇는 설정이
`beard_thin` 또는 `beard_box`인 경우에 적용합니다. 물이 필요한 구조물은
제외합니다. 마을 길과 길 끝은 건물과 맞닿을 수 있지만 지면 검사는 받습니다.

이미 저장된 시작점에는 당시 규칙을 씁니다. 개별 `PRESERVE`와 `SURFACE`
설정은 자동 판정보다 우선합니다. 기존 해변 마을 설정은 유지해도 됩니다.
깎기·메우기 한도를 넘는 비탈에서는 다른 배치를 시도하고 적합한 자리가
없으면 그 후보를 건너뜁니다. 기존 청크의 건물은 다시 만들지 않습니다.

### TD 자연 바이옴에 맞춘 구조물 배치

월드를 열 때 모드와 데이터 팩이 정한 원래 바이옴 목록을 읽습니다.
월드에 실제로 나오는 기존 바이옴은 유지하고, 구조물의 원래 서식지에
어울리는 TD 바이옴을 더합니다. 추가한 바이옴을 근거로 다시 범위를
넓히지는 않습니다. 예를 들어 숲 건물이 강변 숲에 들어갈 수 있어도
그 이유로 늪까지 허용하지는 않습니다.

| 원래 서식지 예시 | 추가할 수 있는 TD 바이옴 |
| --- | --- |
| 사막 | 사막 |
| 숲 | 온대 숲, 온대 소림, 온대 우림, 강변 숲 |
| 어두운 숲 | 온대 숲, 온대 우림 |
| 정글, 듬성듬성한 정글 | 열대림, 열대 소림 |
| 늪 | 담수 늪, 갈대 습지 |
| 눈 덮인 비탈 | 고산 툰드라 |
| 맹그로브 늪 | 맹그로브 늪 |
| 눈 덮인 평원 | 눈 덮인 툰드라, 눈 덮인 북방 소림 |
| 얼어붙은 봉우리 | 빙하 고지대, 고산 툰드라 |

평원 마을은 온대 소림과 강변 숲에도 들어갈 수 있습니다. 마을은 생성
기준점의 바이옴을 확인합니다. 길이나 집이 다른 바이옴에 걸쳐도
그 자체로 탈락하지 않습니다.

특정 지형이나 식생이 필요한 구조물은 원래 허용 목록을 따릅니다.

- 버섯 들판 마을과 전초기지는 일반 숲에 추가하지 않습니다. 버섯 폐광은
  모드가 곰팡이 동굴을 직접 허용한 경우에만 그곳에 생길 수 있습니다.
- 악지 구조물은 일반 초원에, 계절별 공중섬 탑은 지상 숲에 배정하지
  않습니다. 얼어붙은 강의 얼음탑과 깊은 어둠의 폐광도 원래 조건을 유지합니다.
- 벚나무 숲, 꽃 숲, 대나무 정글 전용 야영지는 일반 숲으로 넓히지 않습니다.
  산악형 차원문은 원래 목록에 포함된 산지와 돌 해안 등을 그대로 씁니다.

바다 마을과 전초기지, 수중 도시 두 종류는 차갑거나 일반적인 바다에서
건축 범위 전체가 수심 20칸 이상인지 확인합니다. 강가 잔교와 얼음탑은
별도로 바닥과 수면을 확인합니다.

선택 모드가 없어 허용 목록이 빈 Towns and Towers 변형 7종에는
대체 바이옴을 지정하지 않습니다. 다른 차원 전용 구조물과 설정으로 끈
구조물, 배치 묶음이 없는 구조물에는 새 배치 규칙을 만들지 않습니다. 배치 후보와
실제 생성, 구조물 찾기가 같은 대응표를 씁니다. 모드가 직접 검사하는 지형
조건과 TD의 최소 거리 및 기초 조건을 모두 통과해야 새로 생성됩니다.
기존 청크의 블록은 바뀌지 않습니다.

사진 검사와 함께 저장하는 `structure-biome-coverage.json`에서 구조물별로
원래 일치한 바이옴, TD 적용 후 일치한 바이옴, 해당 월드의 배치 목록을
확인할 수 있습니다. 이 목록은 생성 가능 조건이며 실제 생성 빈도는 아닙니다.

### 모드 마을과 던전의 연결 오류 (1.21.1)

TD가 월드의 데이터팩을 읽을 때 알려진 연결 오류를 보정합니다. 원본 모드 파일은
그대로 두며, 이미 만들어진 마을의 배치 기록이나 블록은 다시 쓰지 않습니다.
구조물 파일을 읽는 보정은 TD를 설치한 모든 월드에 적용됩니다.

- Villages Unbound 1.0.2의 정글과 얼어붙은 바다 마을은 이전 이름으로 남은
  길과 집 연결을 복원합니다. 버섯 들판의 집 3종에는 입구 연결점을 추가합니다.
  정글 주민은 평원 주민 목록을 쓰고 아기 주민은 바닐라 아기 주민을 사용합니다.
- Epic Villages, Epic Witch Huts, Epic Structures Dungeons, Towns and Towers,
  Terralith, Structory, Hopo Better Underwater Ruins와 YUNG's Better Dungeons의
  일부 연결과 파일 경로를 고칩니다. 등대지기·주교·족장 자리는 일반 주민으로
  채웁니다. 실제 파일이 없는 정글 집 14번, 사막 도구 대장장이 집, 천막과
  묘지 일부는 다른 팩이 파일을 제공하지 않을 때만 추첨에서 뺍니다.
- TD 월드에서는 Moog's Structure Lib 4.1.1의 배치 코드가 확인되면
  사원은 모드의 격자 규칙을 따르고, 요새는 모드가 정한 고리 위의 후보만
  사용합니다. 후보가 없으면 추가 배치하지 않습니다.
  바이옴·경사·다른 구조물과의 거리 검사는 유지합니다.

Java 21과 로컬 게임 파일을 사용한 검사 명령입니다. `$mods`는 인스턴스의
`mods` 폴더이며 Moog's 검사는 먼저 현재 브랜치의 common 클래스를 빌드해야 합니다.

```powershell
python -B tools/structure_placement/run_villages_unbound_tests.py --jar "$mods/villages-unbound-1.0.2.jar"
python -B tools/structure_placement/run_structure_resource_repairs_tests.py --mods "$mods"
python -B tools/structure_placement/run_moog_spread_tests.py "$mods/MoogsStructureLib-neoforge-1.21.1-4.1.1.jar" "$mods/MoogsTemplesReimagined-universal-1.21-2.1.1.jar"
```

전용 서버 검사 원본에 `verify-structure-repairs.txt`를 넣고 한 줄에 청크
좌표 한 쌍씩 적습니다. 예를 들어 `229,-162`입니다. Villages Unbound, Epic
Witch Huts, Epic Structures Dungeons가 필요합니다. `structureRepairs`의
`nativeIgnoringBiome`은 바이옴 조건을 풀고 조립한 결과입니다.
`acceptedJungleStarts`는 실제로 배치가 승인된 정글 마을입니다. 두 항목 모두
건물 블록이 전부 놓였는지 확인하는 검사는 아닙니다.

### Realm RPG

Realm RPG Fallen Adventurers places its own remains and underground rooms.
When the mod supplies only a legacy `tags/blocks` file, TD also exposes it to
the 1.21.1 block tag loader. An existing `tags/block` file takes precedence.
This compatibility fix applies on resource load in every world. To check
both tag layouts with the original mod JAR, run the following command after
setting up the NeoForge development runtime.

```text
python -B tools/structure_placement/run_legacy_placement_block_tags_tests.py <Fallen-Adventurers.jar> --java-home <JDK>
```

### Structory와 해저 유적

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

The `structure-site` fast check covers the full monument envelope and a single
shallow corner. A density fixture with `verify-structure-sites.txt`, Structory,
Better Ocean Monuments and YUNG's API also exercises the loaded native templates;
its template checks use controlled substrate, not a visual screenshot assertion.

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

먼저 `--only lush-ruins lush-ruins-data`로 확인합니다.
아래는 이전 강 모드를 쓰던 월드에서 `--lush-cave-ruins-audit`로 측정한 기록입니다.
The audit requires a native random-spread start, underground-jungle generation
anchor, physical mud bricks after FULL generation and structure NBT round-trip.
The pre-spacing 2026-11-14 fixture with LCR 1.3-LTS, Streams 2.17.3, Terralith 2.6.2,
Lithostitched 1.8.1 and C2ME on NeoForge 21.1.264 passed this combined lifecycle:
229 native pieces across 88 FULL chunks, 5,106 physical mud bricks, both repaired
loot tables loaded, and 100 subsequent river-settlement ticks. This fixture is
not evidence of compatibility with every mod in the player's full instance.

## 위치 검색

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

## 검사와 성능

[오프라인 검사 선택](validation.md#offline-checks)과 [전용 서버의 마을 분포 검사](validation.md#density-measurements)를 따릅니다.
구조물 검사에는 실제로 생성된 시작점과 지형 지지 상태를 사용합니다.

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
