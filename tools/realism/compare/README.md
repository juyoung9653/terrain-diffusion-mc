# 같은 지형 비교하기

`python -X utf8 -B tools/realism/compare/run.py`를 실행하면 게임을 열지 않고 [3D 블록 시뮬레이션](../README.md#독립형을-빠르게-확인하기)을 만듭니다. 기본 비교는 **설정 4 → 5**입니다. 출력된 `review.html`에서 해안 서쪽·동쪽이나 겨울 숲 절벽을 고르세요. 드래그로 돌리고 휠로 확대합니다. 옆면을 가리키면 그 높이의 블록이 보입니다. 스페이스로 시점을 유지한 채 전후를 바꿉니다.

이전 **설정 3 → 4**를 보거나 시험 폴더를 직접 고르려면 뒤에 `simulate --pair "$before" "$after"`를 붙입니다. 두 월드는 같은 코드와 조건에서 설정 번호만 다르게 생성해야 합니다. 이전 기후·숲 실험은 `simulate --climate`로 따로 엽니다.

## 게임 사진이 필요한 경우

플레이어가 사진을 요청했거나 셰이더와 원경처럼 게임에서만 보이는 효과를 확인할 때 촬영합니다. [독립형 촬영](../README.md#게임-촬영이나-새-월드-확인이-필요한-경우)의 기본값은 설정 5입니다.

### 기존 설정 1과 3의 사진 비교

설치된 `새로운 세계 (5)`의 시드와 배율을 읽습니다. 같은 빌드로 두 월드를 새로 만들고
지형 설정 1과 3을 각각 적용합니다. 원본 월드의 청크와 강 계산 기록은
가져오지 않습니다. 이전 모드 버전과 비교하는 용도로는 쓸 수 없습니다.

촬영 지점 파일은 아래 모양의 JSON 배열입니다. 수치는 형식 예시입니다.

```json
[
  {"id":"ridge","x":-1,"z":-17,"sideY":150,"aerialY":240,"target":[5,160,80]}
]
```

- `x`와 `z`는 사선 사진을 찍을 블록입니다. 카메라는 블록 가운데에 둡니다.
  항공 사진은 X와 Z에 각각 16.5를 더한 곳에서 찍습니다.
- `sideY`와 `aerialY`는 관전자 발 높이입니다. 두 지형 모두 나무와 수면 위에 잡으세요.
  `target`은 사선 사진에서 바라볼 지점입니다. 항공 사진은 사선 카메라와 목표 사이의
  중간을 봅니다. `aerialTarget`으로 따로 지정할 수 있습니다.
- 기본값은 카메라 주변 반경 8청크입니다. 목표가 더 멀면 계획을 만들 때
  `--radius 12`처럼 늘릴 수 있습니다. 허용 범위는 2~16청크입니다.
  이 범위의 청크가 모두 도착하고 구도가 맞은 뒤 3초 이상 기다립니다.
  더 먼 곳의 Voxy 지형까지 다 그려졌는지는 사진에서 확인해야 합니다.

두 지형에서 각각 한 가지 이상의 필수 바이옴을 지정합니다. 카메라를 두는 블록에서 확인한
바이옴을 씁니다. 두 지형에 공통으로 필요한 바이옴은 `--required-biome`으로 지정합니다.
서로 다르면 `--required-biome-1 minecraft:plains --required-biome-3 minecraft:forest`처럼
각각 지정합니다. 옵션을 여러 번 쓰면 지정한 바이옴이 모두 있어야 합니다.
예시의 이름은 실제 촬영지에 맞춰 바꿉니다. 촬영 전 지점 조사에서 필수 바이옴이 빠지면 중단합니다.

현재 소스와 빌드 기록이 일치하는 JAR을 고릅니다. 첫 실행부터 검사가 끝날 때까지
설정과 빌드를 유지합니다. 변경된 바이옴이 필수 목록에서 빠졌거나 별도로 사전 등록한
촬영 계획이 있으면 중단합니다. 한 단계가 실패하면 다음 명령을 실행하지 않습니다.

```powershell
$env:JAVA_HOME = Join-Path $env:APPDATA 'PrismLauncher/java/temurin-25.0.5.1+2'
$jar = (Get-ChildItem neoforge/build/libs/*+1.21.1.jar).FullName
$tool = 'tools/realism/compare/run.py'
python -X utf8 -B $tool plan peaks-a --sites build/sites.json --td-jar $jar --required-biome terrain-diffusion-mc:ecology/boreal_forest
python -X utf8 -B $tool prepare peaks-a 1
python -X utf8 -B $tool run peaks-a 1
python -X utf8 -B $tool prepare peaks-a 3
python -X utf8 -B $tool run peaks-a 3
python -X utf8 -B $tool verify peaks-a
```

촬영은 `run`에서만 시작합니다. 새 지점이나 재촬영에는 새 이름을 씁니다.
검사를 통과하면 `build/realism/compare/peaks-a/pairs.json`에 지점마다 항공 사진,
사선 사진 순으로 두 지형의 경로와 실제 바이옴을 적습니다. 시간은 맑은 날 정오로 고정합니다.
사진의 최종 판단은 플레이어가 합니다. 비교 결과 파일 자체에는 플레이어 승인 기록이 없습니다.

## 저장된 지형과 사진을 함께 비교하기

아래 명령은 두 클라이언트가 종료되고 저장을 마친 뒤 저장소 루트에서 실행합니다.
월드 경로는 `level.dat`가 있는 복사본 폴더도 받습니다. 가급적 예시처럼 촬영 기록이
있는 상위 폴더를 지정하세요. 이때 저장 완료 기록까지 확인합니다. 두 월드는 시드가 같고
배율이 1이어야 합니다. 원본 플레이어 월드는 사용하지 않습니다.

### 필요한 파일

`$ranges`의 기본 위치는 `build/realism/ranges`입니다. 아래 파일을 같은 조사 결과에서 가져옵니다.

| 상대 경로 | 용도 |
| --- | --- |
| `sights.json` | 촬영 계획의 지점 배열입니다. 위 예시에서 `build/sites.json`을 썼다면 내용과 순서가 같아야 합니다. |
| `criteria.json` | `peakNames`에는 지점 순서대로 조사 구역 이름을 넣습니다. `labels`는 지점 ID별 이름이고 `judgment`는 같은 순서의 확인 항목입니다. |
| `candidate/plan.json` | 시드와 `terrain`에 기록한 각 구역의 이름, 시작 좌표, 한 변의 길이를 읽습니다. |
| `candidate/run.json`과 `candidate-summary.json` | 조사 실행 기록과 그 기록을 확인하는 요약입니다. 요약은 `candidate` 폴더 밖에 둡니다. |
| `candidate/<구역 이름>-1.f32`, `candidate/<구역 이름>-3.f32` | 조사 때 저장한 두 설정의 지형 높이입니다. 파일 크기와 해시가 실행 기록과 맞아야 합니다. |

사진만 찍으면 이 조사 자료가 생기지 않습니다. 다른 위치를 쓸 때도 폴더 구조를 유지하세요.
`package.py`는 `--criteria`로 지정한 파일의 상위 폴더에서 `sights.json`과 `candidate`를 찾습니다.

### 지형 단면과 절벽

```powershell
$tools = 'tools/realism/compare'
$ranges = 'build/realism/ranges'
$out = 'build/realism/compare/peaks-a'
$before = 'build/chunk-profile/peaks-a-p1'
$after = 'build/chunk-profile/peaks-a-p3'
python -X utf8 -B "$tools/profiles.py" --before $before --after $after --ranges $ranges --output "$out/sections.json"
python -X utf8 -B "$tools/cliff_audit.py" --before $before --after $after --ranges $ranges --output "$out/cliffs.json"
```

- `profiles.py`는 사선 카메라에서 목표까지 수평으로 최대 1,024블록을 따라가며
  목표 너머 약 20%까지 조사합니다. 물과 얼음을 포함한 가장 위 지표 블록의 Y를 읽고
  나무와 잎을 제외합니다. 얇은 눈과 반 블록의 실제 두께는 반영하지 않고, 자연석 건물 일부는
  남을 수 있습니다. 양쪽에서 높이를 읽은 지점만 높이차 계산에 씁니다.
  `modelY`는 강과 지표 장식을 적용하기 전 높이를 해수면 이상으로 맞춘 값입니다.
  `mae`는 이 값과 저장된 높이의 평균 절대 차이로, 단위는 블록입니다.
- `cliff_audit.py`는 선택 사항입니다. 조사 자료 중 `sights.json`과 `candidate/plan.json`만
  사용하며, 자바 개발 도구(JDK 21 이상)로 암석 계산 코드를 임시 컴파일합니다.
  단면을 따라 폭 33블록 안에서 이웃과 높이차가 2블록 이상이고 옆에 공기가 있는
  Y 64 이상의 절벽을 조사합니다. `--before`를 생략하면 새 월드만 읽습니다.
  두 월드를 넣어도 각각의 좌표와 Y에서 **새 지형 설정 3**이 예측한 암석과 비교합니다.
  흙·눈·광석·건축물도 노출될 수 있습니다. 일치율로 사진에 보이는 범위나 합격 여부를 판단하지 않습니다.

두 명령은 기존 출력 파일을 덮어쓰지 않습니다. 다시 측정할 때는 새 파일명을 씁니다.

암석이 예상과 다르면 `python -X utf8 -B "$tools/cliff_context.py" --audit "$out/cliffs.json" --after $after --sites coast divide`로 주변을 살펴볼 수 있습니다. `--audit`은 앞서 만든 절벽 조사 결과의 실제 경로를 지정합니다. 입력한 지점은 양쪽 월드에 전체 구역이 저장돼 있어야 합니다. 원본 조사와 같은 결과가 나오는지 검사하고, 서로 다른 암석이 닿는 곳의 주변 블록과 연결된 화강암 범위를 화면에 출력합니다. 조사 경계에 닿는 덩어리는 실제 크기가 더 클 수 있습니다. 어느 생성 단계에서 놓았는지는 저장 결과만으로 알 수 없습니다.

### 비교 화면 만들기

```powershell
python -X utf8 -B "$tools/package.py" peaks-a --criteria "$ranges/criteria.json" --sections "$out/sections.json"
```

`package.py`는 `run.py verify`를 다시 실행하므로 빌드 파일, 촬영 기록, 원본 사진과
검사에 쓴 설정을 유지해야 합니다. 목표 지점 2블록 전까지 단면이 이어지지 않으면 중단합니다.
절벽 조사 결과는 필요하지 않습니다. `$out/comparison.html`에 항공·사선 사진과 단면,
모델 높이로 만든 3D 지형을 담습니다. 3D 지형은 강이나 장식을 놓기 전의 모습입니다.

각 지형의 사진 묶음은 `$out/bundle-p1`과 `$out/bundle-p3`, 원래 갤러리는
`$out/photos-p1`과 `$out/photos-p3`에 보존합니다. 기존 자료와 내용이 다르면 덮어쓰지 않습니다.
새 지형의 빌드 검토에는 `$out/photos-p3/photos.json`을 사용합니다. 승인 기록은 플레이어가
사진을 보고 명확히 동의한 뒤에만 남깁니다.

### 지난 시안의 산지까지 세 가지 비교하기

`python -X utf8 -B tools/realism/compare/versions.py`는 `build/realism/ranges`의 `before`와 `candidate`에서 각각 설정 1과 3으로 계산한 `prior` 구역을 읽습니다. 두 실행의 모델 파일과 설정 1의 높이가 같아야 합니다. 시드 8984794872968810960, X 2600, Z 224에서 시작하는 384×384 구역용입니다. 지난 시안의 설정 3은 당시 실행 기록이 필요합니다. 현재 소스로 다시 만든 설정 3을 지난 시안으로 쓰면 안 됩니다.

`versions.html`을 열고 숫자 키 1, 2, 3을 누르면 같은 구도로 기존 지형, 지난 시안, 이번 시안을 봅니다. 모형은 0.1m로 반올림하고 최고점은 반올림 전 자료에서 찾습니다. 월드에 저장된 블록은 위의 `profiles.py`에서 따로 확인합니다.

도구 자체의 검사는 `python -X utf8 -B tools/realism/compare/test_compare.py`로 실행합니다.
