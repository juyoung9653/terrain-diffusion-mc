# 현실 지형과 실험실

이 기능은 새 월드용이다. 기존 월드의 지형 설정은 그대로 둔다. 시험용 JAR을 실사용 인스턴스에 직접 덮어쓰지 않는다.

## 새 월드에서 선택하기

새 월드의 데이터 팩에서 **Terrain Diffusion · 자연 지형 (독립형)** 을 켜고 월드 유형은 **Terrain Diffusion**을 고른다. 새 설정은 `natural_biomes=true`, `biome_profile=5`, `terralith=false`다. 저장할 때 기본값인 `terralith=false`는 생략될 수 있다. TD 지표 강을 쓸 때는 Streams를 끈다.

- 독립형은 자체 육지 23종, 마인크래프트 바다·해안 12종, 자체 동굴 6종과 마인크래프트 동굴 3종을 쓴다. 다른 모드의 식물과 구조물은 해당 바이옴에 계속 생길 수 있다.
- 기존 월드의 Terralith와 [지표 팩](../../README.md#terralith-compatibility-1211)은 그대로 둔다. 이전 방식으로 새 월드를 만들 때는 기존 지표 팩 위에 **Terrain Diffusion · 현실 지형 (기존 Terralith용)** 을 둔다. 두 설정은 같은 월드 유형을 바꾸므로 함께 켜지 않는다.
- 이 PC의 RPG 구성은 새 인스턴스에서만 Terralith와 `config/td-rpg-worldgen/terrain-diffusion-terralith-1.21.1.zip`을 제외하고 별도 구조물 목록을 쓴다. 원본 목록에는 Terralith 구조물 다섯 개가 필수로 지정돼 있다. 다른 모드도 쓰는 Lithostitched는 유지한다.

### 독립형 설정 5

지역에 따라 한 종류의 암반이 넓게 이어지기도 하고, 다른 암석층이 휘거나 얇아져 사라지기도 한다. 가파른 바위 비탈에서는 약한 층이 더 깎이고 단단한 층은 턱처럼 남는다. 좁은 절벽에서 표면 아래 네 번째 칸에 흙 한 겹이 남던 현상도 줄였다. 위에서부터 흙이 계속 이어진 경우에만 네 번째 칸까지 암석으로 바꾼다.

기존 월드는 설정 1~4를 유지한다. 설정 3은 강 버전 10, 설정 4와 5는 강 버전 11을 쓴다. 같은 강 버전이라도 지형 설정 번호로 구분한다. 저장된 번호를 고치거나 다른 월드의 강 자료를 섞지 않는다.

### 설정 4부터 이어지는 지형과 식생

- 산에서 흘러내린 물과 돌이 골짜기 아래로 퍼지고, 얕은 해안에서는 파도 방향에 따라 모래가 이동한다. 빙하가 깎은 골짜기와 상류 암석을 따라 큰 바위를 배치한다. 모든 만에 석호나 모래톱이 생기지는 않는다.
- 침식, 퇴적, 굵은 입자의 비율, 산사태, 빙하의 흔적과 유입 방향을 한 칸당 4바이트로 모아 표토와 식생이 함께 쓴다. 물이 모여드는 호숫가에는 얕은 자갈·모래 지대를 만든다. 강 굽이에서는 물길 안쪽의 퇴적과 폭 변화를 조정한다.
- 햇빛이 드는 비탈은 따뜻해지고 더운 곳일수록 쉽게 마른다. 산비탈 방향은 나무와 숲 바닥 식물에 함께 반영한다. 같은 청크에서 이미 생긴 나뭇잎과 공터, 숲의 나이와 습도를 보고 고사리·묘목·고사목 등을 놓는다. 물가에서는 물 깊이와 강의 흐름도 확인한다.
- 월드를 만들 때의 근사 계산이다. 다른 모드가 놓는 식물은 직접 바꾸지 않는다. 구조물용 지형 재생은 이 설정의 침식 기록을 복원하지 않으므로 실제 생성 검사를 사용한다.

### 이전 설정 3 → 4 전용 보조 지도

새 설정 5는 [3D 블록 시뮬레이션](#독립형을-빠르게-확인하기)으로 확인한다. 아래 `landforms.py`는 설정 3과 4에서 강·습지·장식을 더하기 전의 높이와 단면을 비교한다. 출력 폴더는 새 경로를 지정한다. 예전 저장 블록까지 추가하면 두 월드의 모드와 기후 차이도 함께 나타난다.

```powershell
python -X utf8 -B tools/realism/preview/relief.py --profile 4 --output "$out/relief.json"
python -X utf8 -B tools/realism/preview/landforms.py --relief "$out/relief.json" --output "$out/terrain.html"
# 서버 검사 인자 --geology -4757 -1982 --geology -6824 11720 --geology -7448 -2680 --geology 1624 168
# 서버 생성 및 재시작 완료 뒤 선택 사항
python -X utf8 -B tools/realism/evidence/landform_blocks.py "$probe" --output "$out/blocks.json"
python -X utf8 -B tools/realism/preview/landforms.py --relief "$out/relief.json" --blocks "$out/blocks.json" --output "$out/map.html"
```

### 가져온 원리와 적용 범위

[TerraFirmaCraft의 기후별 배치](https://terrafirmacraft.github.io/Documentation/1.21.x/worldgen/placement-modifiers/#climate)를 참고했다. 기온, 지하수 깊이, 나무 밀도와 바람을 기존 나무 배치 횟수 안에서 적용한다. 추운 산지에는 낮은 가문비가, 습한 비탈에는 구름숲 하층 식생이, 건조한 땅에는 관목이 자랄 수 있다.

해변 재료는 [미국 해양대기청의 해안 분류](https://response.restoration.noaa.gov/sites/default/files/ESI_Guidelines_V5_2026.pdf#page=21)를 참고해 경사, 파도에 노출되는 정도와 지역의 돌·퇴적물에 따라 바꾼다. [얼음 동굴의 환경](https://www.nps.gov/subjects/caves/ice-caves.htm)과 [지하수에 녹는 암석](https://www.usgs.gov/water-science-school/science/sinkholes)을 참고해 기존 지층, 광물, 온도와 수면에 맞는 동굴을 고른다. 겨울 숲과 구름숲은 같은 지역 안에서 조건에 따라 변한다. 외부 코드나 바이옴 파일을 복제하지 않았다.

## 31가지 변경 범위

| 번호 | 적용 또는 실험 내용 |
| --- | --- |
| 1–4 | 비탈의 돌무더기와 큰 바위, 바람을 탄 나무 모양, 관목·덩굴·쓰러진 나무, 표토를 지형 조건에 맞춘다. |
| 5–7 | 지층을 늘리고 건조한 곳의 샘을 줄인다. 지하 통로와 큰 동굴을 잇고 건물 주변을 보호한다. |
| 8 | 얼음·발광 동굴에 더해 암염·자연황·석고가 서로 다른 암석과 온도·수분 조건에서 드러난다. 세 광물은 곡괭이로 캐서 블록으로 얻는다. |
| 9 | 닫힌 분지에서 물이 빠지는 고개를 찾고 물의 유입·증발·지하 침투·유출을 계산한다. 호수 주변의 지하수면도 달라진다. |
| 10 | 석탄·구리·철·금·레드스톤·청금석·다이아몬드·아연·에메랄드에 맞는 주변 암석을 판정한다. Create와 Excavated Variants가 실제로 등록한 변종을 사용한다. |
| 11–13 | NeoForge에서 서버가 보낸 지역 기후에 맞춰 기본 구름의 높이와 이동, 비와 눈, 안개를 조정한다. Physics Mod가 입자를 고를 때도 같은 지역 기온을 쓰고, Iris에는 습도와 강수 종류를 전달한다. 자체 구름과 안개를 그리는 셰이더가 최종 모습을 정한다. |
| 14 | 처음 시작할 위치 주변의 바닥과 경사를 확인한다. |
| 15 | 독립형은 자체 식생과 해안·동굴 규칙을 사용한다. 기존 Terralith 설정은 설치된 외부 바이옴을 지역 단위로 배치한다. |
| 16–17 | NeoForge 싱글플레이에서 Voxy가 비운 먼 곳에 예상 지형과 숲, 확인한 건물의 윤곽을 그린다. 미탐사 지역은 예상 모습이다. |
| 18 | 이동 방향으로 다음 지형을 미리 요청한다. |
| 19 | 모델 세 개가 추론에 쓰는 그래픽 메모리 예산을 함께 계산한다. 남은 공간이 좁으면 한 번에 한 모델씩 쓴다. |
| 20 | 게임에서 주변 지형·동굴을 찾고, 브라우저 지도에서 최근 검색과 이미 계산한 호수를 확인한다. |
| 21–24 | 흐르는 물의 침식·퇴적, 빙하의 영향, 지하수가 있을 가능성을 지형 생성 시 계산한다. 한곳에 쌓이지 못한 흙의 양은 따로 집계한다. |
| 25–29 | 바람에 노출된 나무와 쌓인 눈, 산사태 흔적, 파도에 깎인 해안과 숲이 자라는 단계를 표현한다. 월드 생성 후 매 틱 변화하는 물리 모의는 포함하지 않는다. |
| 30–31 | 동물이 생길 때 서식지를 확인하고 마을 후보를 고를 때 경사, 물가와 경작지 여건을 반영한다. |

## 호수와 물길

현실 지형 설정 3~5의 새 무한 지표 강 월드에 적용한다. 저장된 강 자료가 있는 월드는 기존 버전의 규칙을 유지한다. 이전 월드의 강 자료를 지우면 이미 생성된 청크와 새 청크가 어긋날 수 있다.

[낮은 고개부터 차례로 찾는 방법](https://arxiv.org/abs/1511.04463)을 참고했다. 지형 원본에서 낮은 지점을 찾고 사방과 대각선으로 번져 가며 바깥으로 물이 넘을 높이를 찾는다. 지형 원본의 한 칸은 기본 모델에서 30m다. 한 분지당 반경 192칸, 방문 49,152칸까지 살펴본다. 범위 끝에서 계속 높아지는 사면은 물넘이로 쓰지 않는다. 가장 낮은 곳과 수면이 같은 블록 높이인 웅덩이도 제외한다.

빗물이 모이는 쪽을 최대 64칸 거슬러 올라가 유입량을 추정한다. 강수량이 부족하면 물높이를 내리고, 작아진 수면도 유지할 수 없으면 호수를 만들지 않는다. 저장량은 원본 고도와 격자 크기로 계산한 ㎥다. 유입·증발·침투·유출은 같은 기준으로 환산한 상대량이다. 실제 강물의 초당 유량으로 사용할 수 없다. 월드 생성 때 한 번 결정되므로 이후 비나 채굴로 호수 전체를 다시 계산하지 않는다. 물이 넘는다고 모든 골짜기에 별도 물길을 새기지는 않는다.

## 지형 찾기

권한이 있는 플레이어는 예를 들어 `/td-find peak 4096`으로 주변 산봉우리를 찾는다. 반경은 64~16,384블록이고 기본은 4,096블록이다. 검색 결과에 자료의 출처가 붙는다. 예상 위치에서는 생성 뒤 다른 모드의 영향으로 지형이 달라질 수 있다. 좌표를 누르면 이동 명령이 입력되고 직접 실행해야 이동한다.

| 찾는 곳 | 명령에 쓸 이름 |
| --- | --- |
| 산봉우리, 능선, 절벽 | `peak`, `ridge`, `cliff` |
| 계곡, 평야, 해안, 알려진 호수 | `valley`, `plain`, `coast`, `lake` |
| 암염, 석고, 자연황 동굴 | `salt_cave`, `gypsum_cave`, `sulfur_cave` |
| 얼음 동굴, 발광 동굴, 지하 호수 | `ice_cave`, `glow_cave`, `underground_lake` |

`/td-find status`로 상태를 보고 `/td-find cancel`로 중단한다. `/td-explore`를 열면 같은 월드의 같은 시드와 배율에서 월드 주인의 최근 성공한 검색과 계산된 호수 최대 64곳을 볼 수 있다. 최근 결과는 월드를 닫으면 지운다. 웹 지도는 이 PC에서만 연다.

## 지역 기후와 높이

독립형 설정 3~5의 육지에서는 지역 기온과 그 기온을 계산한 평균 해발고도를 한 쌍으로 쓴다. 주변보다 높은 지점은 더 차갑게, 낮은 지점은 더 따뜻하게 계산한다. 해발고도 전체를 한 번 더 빼지 않는다. 바다는 수심에 따라 기온을 내리지 않는다. 배율과 관계없이 지형 원본의 미터 단위로 계산한다.

지역 강수량과 기온으로 습한 정도를 추정한다. 지점과 주변의 고도 차 1km당 기온 차는 약 5.5~7℃다. 따뜻하고 습하면 차이가 작고, 건조하거나 매우 추우면 커진다. [캐스케이드 산맥 기온 관측 연구](https://agupubs.onlinelibrary.wiley.com/doi/10.1029/2009JD013493)와 [산림 한계선의 생육기 온도 연구](https://onlinelibrary.wiley.com/doi/full/10.1111/j.1365-2699.2003.01043.x)를 참고했다. 이 수치는 게임의 연평균 기후에 맞춘 근삿값이다. 계절별 기온이나 생육 기간은 별도로 계산하지 않는다.

산지 숲은 주변의 기복과 서늘해진 정도를 함께 본다. 나무가 자랄 확률에는 추위, 바람, 건조함을 반영한다. 눈은 그 지점의 기온과 눈이 남기 쉬운 지형을, 빙하는 추위와 기복, 경사 등을 본다. 해수면, 바닷가의 범위, 지층, 물길을 정하는 기존 높이 기준은 유지한다. 다른 지형 설정은 이전 기온 계산을 쓴다.

## 지역 날씨와 원경

플레이어 주변 32×32칸에서 비와 눈을 구분한다. 기후 자료가 메모리에 없거나 범위를 벗어난 곳은 기존 바이옴의 판정을 따른다. 원래 비가 오지 않는 바이옴은 그대로 둔다. 입자용 온도 보정은 클라이언트에서 강수 효과를 만드는 동안에만 작동한다. Voxy가 기본 안개를 끄면 다시 켜지 않는다. Photon을 쓸 때는 셰이더가 받은 지역 습도와 강수 정보를 확인한다.

원경은 최대 1,536블록까지 표시한다. 이미 그린 지형과 건물을 가리지 않도록 화면의 깊이를 확인한다. 새 청크를 강제로 생성하거나 Voxy에 예상 지형을 저장하지 않는다. Voxy 0.2.12-alpha와 이 PC의 Photon 조합 및 기본 Voxy를 대상으로 한다. 비활성 상태나 지원하지 않는 셰이더에서는 이 기능이 작동하지 않을 수 있다. `-Dtd.realism.horizon=false`로 끌 수 있다.

## 그래픽 메모리

`inference.gpu_memory_mib=0`은 자동이다. GPU 하나를 식별하면 전체의 60%를 출발점으로 잡고, 현재 여유와 모델을 올릴 최소 공간을 고려한다. 감지할 수 없으면 4,096MiB를 쓴다. 양수는 직접 지정한 MiB, `-1`은 제한 해제다. 4,096MiB 미만이거나 `inference.offload_models=true`이면 세 모델을 번갈아 쓴다. [ONNX Runtime의 CUDA 메모리 설정](https://onnxruntime.ai/docs/execution-providers/CUDA-ExecutionProvider.html#gpu_mem_limit)은 추론에 할당하는 메모리 영역에만 적용된다. 드라이버, 게임, 셰이더까지 합친 사용량은 더 클 수 있다.

## 산맥과 지층

기존 지형 설정 1의 높이 분포를 출발점으로 삼는다. 판이 밀리는 방향과 압축 강도로 산맥을 만들고, 넓은 구역의 평균 높이와 낮은 쪽 5% 지점의 높이 차로 평원과 산악 지대를 구분한다. 주변에 비해 솟은 능선과 골짜기의 차이를 키우되 평지·해수면 근처·이미 가파른 산에서는 효과를 줄인다. 봉우리 끝은 배율 6에서도 건축 공간이 남도록 완만하게 제한한다.

모델의 30m 격자에서 먼저 계산하므로 강과 지표가 같은 높이 자료를 쓴다. 바위의 단단한 부분과 약한 부분, 절벽과 지하의 암석은 같은 지층의 기울기를 따른다. 완만해지는 절벽 아래에서는 위에서 떨어져 나온 돌의 종류를 확인한다. 이미 설치된 외부 지형 지도에는 새 산맥 보정을 적용하지 않는다.

산맥과 물길을 함께 고려하는 접근은 [Cordonnier 외 연구](https://onlinelibrary.wiley.com/doi/10.1111/cgf.12820)를, 빙하가 지나간 골짜기와 강이 판 골짜기의 차이는 [미국 국립공원관리청의 지형 해설](https://www.nps.gov/articles/ushapedvalleysfjordshangingvalleys.htm)을 참고할 수 있다. 이 모드는 각 지점의 높이·기후·유역 단서로 모양을 근사한다. 오래된 지층이 실제로 이동한 연대나 빙하의 이동 이력을 복원하지는 않는다.

## 같은 지형을 빨리 비교하기

프로젝트 루트에서 실행한다. 각 출력에는 새 경로를 쓴다. 기본값은 이 PC의 PrismLauncher 자바와 FP16 모델을 사용한다. 처음 실행할 때는 다른 게임 검사와 GPU 작업을 멈춘다.

```powershell
python -B tools/realism/lab.py build/experiment/input --size 384 --trials 16
python -B tools/realism/lab.py build/experiment/variants --replay build/experiment/input --trials 32
python -B tools/realism/lab.py build/experiment/live --replay build/experiment/input --serve
```

첫 명령은 기존 설정 2와 새 설정 3을 같은 시드에서 계산하고, 새 지형을 나눠 요청해도 높이가 완전히 같은지 검사한다. 기존 세이브를 불러오지 않는다. 둘째는 높이·기온·강수량을 고정하고 지형 보정만 여러 번 실행한다. 모델, 대륙, 기후, 시드나 입력 범위가 바뀌면 첫 명령부터 다시 실행한다.

`relief.html`에서 후보와 동서 단면을 비교한다. 셋째 명령이 출력하는 이 PC 전용 주소를 열면 침식·퇴적·빙하·산사태·해안·지층을 바꿔 볼 수 있다. 종료는 Ctrl+C다. 실험값은 게임에 자동 적용되지 않는다.

`summary.json`의 높이는 모델 해발고도(m)다. 게임 블록 높이와 다르다. 후보는 경사 정도로 정렬한다. 재계산 시간에는 모델 추론, 청크 생성, 게임 화면 표시가 포함되지 않는다.

## 독립형을 빠르게 확인하기

**지형·블록·식물은 3D 블록 시뮬레이션으로 먼저 확인한다.** 아래 명령으로 설산, 해안, 겨울 숲, 분지의 같은 위치를 비교한다. 게임을 열거나 사진을 찍지 않는다. 출력된 `review.html`은 인터넷이 없어도 열린다.

```powershell
python -X utf8 -B tools/realism/compare/run.py
```

기본 비교는 **설정 4 → 5**다. 해안 절벽의 ‘지표 블록’ 화면에서 시작한다. **해안 서쪽**, **해안 동쪽**, **겨울 숲 절벽** 버튼으로 가까이 간다. 왼쪽 버튼을 누르고 끌면 회전하고 오른쪽 버튼으로 끌면 이동한다. 휠로 확대하고 스페이스로 같은 시점에서 전후를 바꾼다. 옆면을 가리키면 그 높이의 재료가 표시된다.

두 시험 월드가 모두 완성한 청크에서 지표·물·눈·식물을 읽는다. 이웃 지면보다 높아 드러난 절벽 옆면은 높이별 실제 블록을 쓰고 공기는 비워 둔다. 물과 얼음을 숨기면 가려진 곳도 볼 수 있다. 옆면 재료의 차이는 양쪽이 함께 드러난 깊이까지만 센다. 바깥쪽 회녹색 면은 표본을 자른 경계다. 지하 동굴 전체와 게임의 텍스처·조명·셰이더는 재현하지 않는다.

기본 명령은 `build/structure-density` 아래에서 현재 코드로 처음 생성하고 다시 열어 검사한 두 월드를 찾는다. **이전 설정 3 → 4**를 비교하거나 설정 4 → 5의 시험 폴더를 직접 고를 때는 아래 순서로 지정한다. 두 경우 모두 같은 코드로 만들고 설정 번호를 제외한 시드, 배율, 모드, 모델과 검사 순서를 맞춘다.

```powershell
python -X utf8 -B tools/realism/compare/run.py simulate --pair "$before" "$after"
```

각 폴더는 독립형 시험 서버의 입력 목록과 두 차례의 성공 기록, 저장된 월드를 포함한다. 자료가 없으면 [시험 서버 실행 절차](../river_planner/surface/README.md#전용-서버-검사)에 따라 별도 폴더에서 각각 `--infinite --biome-profile 4`와 `--infinite --biome-profile 5`를 쓴다. 두 실행에 같은 모드와 `--window 3 -2 3 4`를 지정하고 아래 네 지점을 순서대로 넣는다. 플레이어의 월드는 사용하지 않는다.

```text
--geology -4757 -1982 --geology -6824 11720 --geology -7448 -2680 --geology 1624 168
```

### 이전 기후·숲 실험

지형 입력에 다른 규칙을 적용한 예측을 보려면 아래 명령을 쓴다. 각 화면의 입력과 한계는 다음과 같다.

```powershell
python -X utf8 -B tools/realism/compare/run.py simulate --climate
```

| 보기 | 비교할 수 있는 내용 | 한계 |
| --- | --- | --- |
| 지역 기후 | 같은 지형에서 이전 높이별 색과 새 기후로 예상한 눈·바위·식생을 비교한다. **기온 보기**를 켜면 실제 두 기온 계산식의 차이를 본다. | 이전 색은 모형의 표시 방식이다. 눈 덮임은 눈이 남을 것으로 예상하는 비율이다. 실제 블록이나 강설량은 따로 측정하지 않았다. |
| 숲 변화 | 겨울 숲과 호수 분지에서 이전 숲 보정 결과와 새 기후 규칙을 비교한다. 저장한 지면과 나무 후보 위치, 난수 입력은 같다. | 나무 모양과 배치 순서는 근사한다. 바닥의 눈과 물은 저장 당시 상태다. 다른 모드의 장식과 건물은 다시 배치하지 않는다. |
| 지표 보정 | 설산, 해안, 겨울 숲, 분지에서 산맥 계산 뒤 모드의 지표 보정식을 다시 실행한다. 지점마다 144×144칸이다. | 물, 습지, 실제 나무를 더하기 전이다. 양쪽 색에 같은 기후 규칙을 쓴다. |
| 넓은 산맥 | 설산, 해안, 겨울 숲에서 저장한 설정 1과 3의 512×512칸 지면을 비교한다. | 지형은 과거 두 설정의 결과다. 양쪽 색에 같은 기후 규칙을 쓴다. 분지에는 같은 범위의 자료가 없다. |
| 저장 블록 | Terralith를 사용한 시험 월드와 독립형 초안의 같은 위치에서 표면, 물, 눈, 줄기와 잎을 꺼낸다. | 둘 다 기후 변경 전의 자료다. 텍스처나 셰이더는 재현하지 않는다. |

지역 기후에서 지면을 누르면 그곳의 Y가 선택된다. 표에서 다른 장소를 누르면 같은 높이를 바로 볼 수 있다. 지면 한 칸은 이 자료에서 해발 약 30m 구간이다. 표에는 그 높이에 해당하는 육지의 평균값을 표시한다. 기온은 화면용 자료에 0.5℃ 단위로 저장하며, 모드의 식생·적설 계산에는 반올림하기 전 값을 쓴다.

기존 숲 범위를 켜면 예전 외부 숲이 차지했던 칸이 보인다. 잎이 덮은 비율은 그 안에서 계산한다. 차이 강조는 화면 전체를 대상으로 한다. 지형에서는 높아진 곳과 낮아진 곳을, 숲에서는 잎이 새로 덮거나 사라진 곳을 구분한다. 같은 모형의 전후 수치를 비교한다. 저장된 값과 예상값은 따로 본다.

### 기후·숲 실험의 입력과 계산 범위

이 PC의 시드 `8984794872968810960`, 배율 1, 30m 자료를 쓴다. 두 시험 월드 `build/chunk-profile/r11c-p3`, `ind-v2-p3`의 저장된 청크와 강 입력, `build/realism/completion/candidate` 및 `build/realism/independent/relief-input`의 지형 자료가 필요하다. 보정 전 보고서 `independent.json`, `canopy.json`, `vegetation-base.json`은 `build/realism/independent`에 있다. Python, NumPy, JDK 21과 이 PC의 로컬 게임 자료에서 읽은 나무 크기 범위를 사용한다. 이미 만든 HTML을 볼 때는 이 준비가 필요 없다.

- 숲 비교에는 같은 폴더의 `reviews/76bf7e9f6a6c3039b822/review.json`과 그 기록에 연결된 결과, `regional-climate/sources-fef0e0a926.zip`이 필요하다. 이전 규칙과 시드, 지면, 나무 후보 입력이 맞는지 검사한다.
- 저장 블록을 읽은 뒤 숲을, 지면을 계산한 뒤 기후를 구한다. 사용 가능한 논리 프로세서가 4개 이상이면 이 두 작업을 동시에 진행한다. 입력이 바뀐 단계만 다시 계산한다. 화면만 고쳤다면 계산 결과를 그대로 쓴다. 같은 출력은 새 검증으로 세지 않는다.
- 단계 하나를 강제로 다시 계산하려면 `python -X utf8 -B tools/realism/review.py --refresh climate`를 쓴다. 저장 블록은 `blocks`, 숲은 `forest`, 지형은 `relief`를 지정한다. `--refresh`는 여러 번 쓸 수 있다.
- 시드, 배율, 범위, 모델, 산맥이나 기후 계산이 바뀌면 새 입력을 마련한다. 이전 입력으로 계산한 결과는 그 지형에 한정한 실험이다. 입력이 없으면 게임을 자동으로 시작하지 않는다.
- `build/realism/independent/reviews` 아래에 입력별로 화면을 보존한다. 지역 기후 실험은 `experiment.json`에 기록한다. 이전 세 파일의 숲 보정에만 적용한 [플레이어의 모형 검토 절차](../../README.md#offline-simulation-review)와 구분한다. 서버 검사와 설치 전 확인은 별도로 유지한다.

### 게임 촬영이나 새 월드 확인이 필요한 경우

게임에서만 보이는 효과나 플레이어가 요청한 사진은 같은 시드와 카메라에서 바뀐 곳을 먼저 본다. 파일이 그대로인 서버와 완료된 사진은 다시 실행하지 않는다. 강·수위·마을 생성 규칙이나 모드 구성이 달라져 그 결과에 영향을 주면 새 서버와 재시작 검사를 함께 한다. 지형이나 바이옴이 바뀌면 새 청크와 비어 있는 강 자료를 쓴다. 저장한 지형을 재생한 결과는 통합 검사로 쓰지 않는다.

1. 기존 Terralith 조합에서 분리한 RPG 시험용 사본을 이용한다. 이 PC의 구조물 목록을 바꿀 때는 새 경로에 동반 파일을 만든다. 변환기는 이글루·마녀 오두막에서 Terralith 항목을 빼고, Terralith 전용 세트 하나를 제외하고, 숲·타이가 태그 두 개를 선택 사항으로 만든다. 나머지 구조물의 순서와 가중치, 실행 코드를 보존한다.
2. `fixtures/independent/criteria.json`과 `sights.json`에서 설산·해안·겨울 숲·호수 분지를 고정한다. 이전 표본에서 외부 숲이 선택된 두 곳과 대조 지점 두 곳이다. 동굴은 `caves.json`의 여섯 좌표에서 각각 수평으로 축마다 10칸, 수직으로 16칸 이내를 확인한다.
3. 사진 위치가 정해진 독립형 검사에서는 카메라 지점만 미리 읽는다. 촬영 시 100틱, 항공과 사선 두 구도, 맑은 정오, 화면 준비 확인은 유지한다. 월드 로딩 실패 화면에 멈춘 촬영 사본은 원인을 남기고 종료한다. 일반 조사와 구조물 성능 측정에는 이 단축 절차를 적용하지 않는다.
4. 촬영이 끝나면 최종 저장 파일에서 실제 동굴 여섯 곳과 완성된 청크의 바이옴을 확인한다. 높이와 유출량은 두 실행에서 함께 생성된 지형 자료만 비교한다. 게임을 다시 시작하지 않는다.

독립형 촬영의 기본값은 **설정 5**다. `$source`는 원본 인스턴스의 `minecraft` 폴더, `$td`는 새로 빌드한 모드 파일, `$out`은 새 결과 폴더, `$name`은 사용하지 않은 실행 이름이다.

```powershell
$family = "td-structure-family-order-1.0.jar"
$sites = "tools/realism/fixtures/independent"
$compare = "tools/realism/compare/run.py"
python -X utf8 -B tools/structure_placement/independent_families.py "$source/mods/$family" "$out/$family"
python -X utf8 -B $compare plan $name --td-jar $td --independent-companion "$out/$family" --independent-biomes "$sites/caves.json" --sites "$sites/sights.json" --radius 10 --required-biome terrain-diffusion-mc:ecology/glacial_highlands
python -X utf8 -B $compare prepare $name 5
python -X utf8 -B $compare run $name 5 --timeout 4200
python -X utf8 -B $compare verify $name
```

이전 설정은 `plan`에 `--independent-profile 3` 또는 `--independent-profile 4`를 붙이고 `prepare`와 `run`에도 같은 번호를 쓴다. 높이가 동일했던 설정 3의 촬영 자료만 이전 폴더(`$previous`)와 `python -X utf8 -B tools/realism/evidence/independent.py $previous "build/chunk-profile/$name-p3" --output "$out/independent.json"`으로 대조한다.

## 변경 범위별 검사

관련 규칙에 맞는 명령만 고른다. 지형·지질·탐색·식생·화면·저장 자료 분석을 모두 한 번에 실행할 필요는 없다.

```powershell
python -B tools/realism/terrain/run.py
python -B tools/realism/geology/test_geology.py
python -B tools/realism/geology/test_minerals.py
python -B tools/realism/find/run.py
python -B tools/realism/find/test_explorer.py
python -B tools/realism/strata/run.py
python -B tools/realism/nature/run.py
python -B tools/realism/horizon/test_horizon.py
python -B tools/realism/evidence/test_scan.py
python -B tools/realism/evidence/test_lake_extent.py
```

실제 강과 마을은 `tools/river_planner/surface/run.py`의 `--infinite --biome-profile 5`로 새 월드 생성과 재시작을 모두 검사한다. 촬영은 `tools/chunk_profile/run.py prepare`에 `--realism-preview --without-streams --td-surface-rivers`를 추가한다. 이 옵션은 이 PC의 지정된 모드 조합을 대상으로 한다. 독립형 숲의 외관은 [시뮬레이션으로 먼저 확인한다](../../README.md#offline-simulation-review). [게임 사진 검토 절차](../../README.md#player-photo-review)는 촬영이 필요할 때 적용한다.

### 기존 일곱 곳 촬영 자료 확인하기

게임이 정상 종료되고 지형이 저장된 뒤에만 확인한다. `fixtures/completion/criteria.json`과 `sights.json`에 정한 시드와 구도를 사용한다. 첫 다섯 곳은 이전 시안과 같은 위치다. 추가 두 곳은 추운 숲과 골짜기 호수다. 촬영은 모두 맑은 정오에 마친다.

설정 3~5는 촬영이 모두 끝나면 앞서 다녀온 지역에서 비와 눈을 각각 검사한다. 게임 화면에만 잠깐 비 오는 새벽을 적용하고 `LevelRenderer.tickRain`을 별도로 호출한다. 서버에 폭풍이나 눈을 만들지 않는다. `receipt.json`에서 다음을 확인한다.

- `weatherAudit.trials`에서 각 지점의 예상 강수와 지역 판정, `physicsRainSubmitted`와 `physicsSnowSubmitted`를 대조한다. 32×32칸 안에서 생성 요청이 들어온 입자만 센다. 0건은 미관측이다.
- Iris가 받은 강수 종류와 강도, 습도는 별도로 확인한다. `terrainFogCanceled`는 기본 안개가 취소된 횟수다. 셰이더가 그린 최종 안개는 사진에서 확인한다.
- `restored`와 `serverRestored`는 시간과 날씨를 되돌렸는지 나타낸다. `biomeVisualReview.observer`에서 관전자 복원을 확인한다.
- `launcher.log`에 `TD horizon building batch submitted`가 남으면 원경에 건물을 포함해 그리기를 요청했다. 이 기록만으로 특정 건물이 가려지지 않았다고 판정할 수 없다.

아래 예시에서 `$old`는 강 자료 형식 9의 이전 촬영 폴더, `$new`는 형식 10의 새 촬영 폴더, `$server`는 재시작까지 마친 지표 강 검사 폴더다. `$out`은 이들 폴더 밖에 새로 만든 빈 폴더다.

```powershell
python -X utf8 -B tools/realism/lakes/run.py "$old/saves/chunk-profile/data/terrain_diffusion_surface_rivers" --output "$out/lakes.json"
python -X utf8 -B tools/realism/evidence/lake_extent.py --reference-run $old --run $new --lakes "$out/lakes.json" --output "$out/water.json"
python -X utf8 -B tools/realism/evidence/scan.py $new --sights tools/realism/fixtures/completion/sights.json --radius 4 --lakes "$out/lakes.json" --output "$out/blocks.json"
python -X utf8 -B tools/realism/evidence/caverns.py $server --output "$out/caverns.json"
```

`lakes.json`은 기존 높이 자료로 계산한 예상 범위다. `water.json`은 고정한 두 분지의 수면 높이에서 실제 물·수초·얼음과 나머지 블록을 구분한다. 아직 생성하지 않은 청크를 마른 땅으로 세지 않는다. 물가 바깥의 흐르는 물은 유입·유출 방향을 추가로 살펴볼 후보로만 쓴다. `blocks.json`에는 다른 모드가 배치한 광석과 식생도 포함된다.

## 넓은 구역에서 비교하기

`--survey`는 여러 구역과 지형 설정을 한 번에 처리한다. `coarse`의 좌표와 크기는 넓은 영역을 나타내는 격자 단위다. 한 칸이 모델 높이 자료의 256칸이다. `terrain` 좌표는 모델 격자 단위다. 배율 1에서 한 칸이 게임 안 1블록과 대응한다. 아래는 `plan.json` 예시다.

```json
{
  "seed": "8984794872968810960",
  "profiles": [1, 3],
  "coarse": [{"name": "region", "x": -16, "z": -16, "size": 32}],
  "terrain": [{"name": "peaks", "x": 2600, "z": 224, "size": 384}],
  "seams": true
}
```

```powershell
python -B tools/realism/lab.py build/range-study --survey plan.json
python -B tools/realism/relief_metrics.py build/range-study --output build/range-summary.json
```

`seams`가 참이면 새 지형을 두 구역으로 나눈 결과와 강 계산에서 읽은 결과를 전체 높이와 비교한다. `relief_metrics.py`는 NumPy가 필요하다. `relief96.meanP90Range`는 96×96칸마다 상위와 하위 5%를 제외한 뒤 남은 높이차의 평균이다. 영역에 온전히 포함된 정사각형 중 육지가 70% 이상인 곳만 집계한다. 높이를 게임 배율 1에 맞춰 블록으로 환산하지만 실제 장식·강·수목을 반영하기 전 수치다.

설정 1과 3을 함께 계산하면 `paired`에 같은 땅의 높이차도 기록한다. 두 지형 모두에서 물 위로 드러난 칸이 70% 이상인 96×96 구역을 고르고, 그중 공통 육지만으로 위와 같은 방식으로 높이차를 구한다. 각 구역은 같은 비중이다. `beforeMeanP90Range`와 `afterMeanP90Range`는 기존과 새 지형의 평균 높이차이고, `ratio`는 새 값을 기존 값으로 나눈 배율이다. 비교할 땅이 부족하거나 기존 값이 0이면 배율을 비워 둔다.

지형 윤곽은 [넓은 산맥 보기](#이전-기후숲-실험)에서 비교한다. 게임 화면의 효과는 필요할 때 [같은 구도로 촬영한 사진과 실제 저장 단면](compare/README.md)으로 확인한다.

### 같은 산지를 다시 조사하기

[촬영과 지형 조사에 쓴 좌표](fixtures/ranges/)는 배율 1, 시드 8984794872968810960용이다. `verify.json`에는 조사할 12개 구역, `sights.json`에는 사진을 찍을 다섯 곳, `criteria.json`에는 판단 기준과 촬영지에 대응하는 구역 이름이 있다. `prior`와 `river`는 일부 겹친다. 이전 실행의 파일이 있으면 새 결과 폴더를 쓴다.

```powershell
$ranges = 'build/range-study-new'
$fixed = 'tools/realism/fixtures/ranges'
python -X utf8 -B tools/realism/lab.py "$ranges/candidate" --survey "$fixed/verify.json"
python -X utf8 -B tools/realism/relief_metrics.py "$ranges/candidate" --output "$ranges/candidate-summary.json"
Copy-Item -LiteralPath "$fixed/sights.json","$fixed/criteria.json" -Destination $ranges
```

[사진 비교](compare/README.md)의 `plan` 명령에는 `--sites "$ranges/sights.json" --radius 10 --required-biome terrain-diffusion-mc:ecology/glacial_highlands`를 썼다. 실제 월드의 시드와 배율을 먼저 확인한다. 촬영 사진에서 보이는 높이와 모델 수치는 다를 수 있다.

### 다른 시드에서 확인하기

`holdout.py`는 **기존 설정 1**로 조사한 광역 지도에서 먼저 위치를 고정한다. 산지와 평지에는 사방이 육지인 곳을 쓴다. 광역 격자 한 칸의 평균 고도와 하위 5% 지점 고도의 차이가 고산은 520m 이상, 낮은 산은 280m 이상, 평지는 20~100m인 곳을 찾는다. 자세한 수치와 동점 처리 순서는 [선정 코드](holdout.py)에 있다.

후보 사이를 최소 4,096칸 띄운다. 목표는 산지 네 곳, 평지 두 곳, 해안과 바다가 각 한 곳이다. 산지 두 유형을 포함해 세 곳 이상과 평지 두 곳을 확보했는지는 결과 계획의 `selection.coreReady`로 확인한다. 빠진 곳은 `selection.missing`에 기록한다. 결과를 보고 위치를 바꾸지 않는다.

```powershell
$folder = 'build/range-study-independent'
python -X utf8 -B tools/realism/lab.py "$folder/coarse" --survey tools/realism/fixtures/ranges/zero.json
python -X utf8 -B tools/realism/holdout.py "$folder/coarse" --seed 0 --output "$folder/plan.json"
python -X utf8 -B tools/realism/lab.py "$folder/fine" --survey "$folder/plan.json"
python -X utf8 -B tools/realism/relief_metrics.py "$folder/fine" --output "$folder/summary.json"
```

같은 순서로 `positive.json`은 시드 314159265, `negative.json`은 시드 -7243932561739974127을 쓴다. 처음에 구역을 고른 기준과 실제 384×384칸을 조사한 수치는 축척이 다르다. 해안과 바다에서 육지 면적이 부족하면 높이차를 계산하지 않는다.
