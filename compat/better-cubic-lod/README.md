# TD 지표 우선 생성 실험판

Minecraft 1.21.1, NeoForge 21.1.264, TD 2.3.0의 Orogeny v6, Better Cubic Chunks 0.1.10과 Voxy 0.2.12-alpha를 대상으로 한다. 다른 모드가 파일 버전을 확인하므로 BCL 버전 이름은 그대로 두었다. TD와 BCL은 같은 검사에 사용한 조합으로 함께 설치한다.

## 빌드 경로

`feature/orogeny-regional` 저장소 루트에서 실행한다. TD 개발 파일은 `neoforge/build/moddev`, 큐브 검사 자료는 `build/cubic-bench`에서 읽는다. Gradle 캐시는 기본적으로 저장소의 `.gradle`을 쓴다. 이 PC처럼 다른 작업 폴더와 캐시를 공유할 때는 먼저 아래 명령을 실행한다.

```powershell
$env:GRADLE_USER_HOME = Join-Path (Split-Path -Parent (git rev-parse --path-format=absolute --git-common-dir)) ".gradle"
```

기존 빌드를 보존하려면 `python -X utf8 -B compat/better-cubic-lod/assemble.py --out-dir build/cubic-bench/new-bcl`처럼 새 출력 폴더를 지정한다.

## 동작

- TD 지형 정보가 메모리에 있으면 해당 청크의 지면과 강바닥, 동서남북으로 맞닿은 경계에서 드러나는 절벽까지만 기본 생성한다. 평지에서는 지표가 든 한 층이 기준이다. 필요한 높이 정보가 없으면 기존 생성 방식을 따른다.
- 동굴이 열리면 BCC가 연결된 방향으로 생성을 요청한다. 그중 플레이어가 바라보는 쪽의 가까운 큐브를 한 번에 최대 4개까지 우선 처리한다. 막혀서 보류한 지하는 옆 큐브와 묶어 미리 생성하지 않는다.
- 실제 플레이어 주변은 각 방향으로 한 큐브까지 미리 불러온다. 낙하·이동·구조물 때문에 요청한 위치에서는 추가로 주변 지하를 열거나 동굴 탐색을 시작하지 않는다.
- 관전 모드 외에는 플레이어가 있는 곳과 이동할 다음 청크에 대해 아래 80블록을 요청한다. 수중에서는 96블록, 낙하 중에는 속도에 따라 최대 256블록까지 요청한다. 실제 생성이 끝나야 블록을 사용할 수 있다.
- 원래 배치된 구조물의 위치와 부품 범위를 읽는다. 여러 부분으로 구성된 바닐라 구조물은 해당 부품만, 한 덩어리이거나 다른 모드의 배치 코드가 개입한 구조물은 전체 범위를 요청한다. 지나치게 큰 구조물과 아직 읽히지 않은 원본 청크에는 적용이 제한된다.
- Voxy에는 전송이 끝난 실제 큐브만 보낸다. 아직 도착하지 않은 구간과 실제 공기를 구분한다.
- 기본 큐브와 주변 로딩은 16×16×16블록이다. 세로로 이어진 큐브를 필요에 따라 한 번에 최대 4개까지 생성하는 BCC 기본 설정을 쓴다.
- 1.0.6부터 새 오버월드에서는 4×4×4개의 큐브를 한 묶음으로 압축한다. 범위는 64×64×64블록이다. 비어 있는 자리는 생성하지 않는다. 읽을 때에는 요청한 큐브 하나를 반환한다. 최근에 압축을 푼 내용을 최대 4 MiB까지 메모리에서 재사용한다.
- 변경된 큐브를 임시 기록에 먼저 쓰고, 저장 시 바뀐 묶음만 다시 압축한 뒤 영역 파일을 교체한다.
- 1.0.7부터 새 TD 큐브 오버월드의 청크 열 정보는 `region/r.X.Z.bclc`에 저장한다. 4×4청크씩 묶어 압축해 열마다 최소 4 KiB를 쓰던 빈 공간을 없앴다. 기존처럼 한 파일이 32×32청크를 담당한다. 블록은 계속 `cubes/*.bcl4`에 저장한다. 엔티티, 주민의 활동 위치(POI), 다른 차원의 저장 형식은 유지한다.

## 저장 호환성

묶음 저장은 4×4×4 큐브 형식만 지원한다. 초기 1×1×4와 2×2×4 묶음은 열지 않는다. 저장 형식 표식을 바꾸거나 기존 세이브를 새 형식으로 자동 변환하지 않는다. 새 월드를 만들어 사용한다.

새 월드에서 열 정보만 기존 .mca에 저장하려면 `-Dbettercubiclod.packColumns=false`를 사용한다. 새 저장 방식은 처음 만드는 64³ 큐브 월드의 비어 있는 region 폴더에서만 켜진다. `region/bcl-columns-v1.marker`와 `cubes/bcl-packed-v1.marker`를 포함해 월드 전체를 함께 백업한다. 열 기록을 쓸 때는 .pending에 먼저 기록하고 저장 시 변경된 묶음을 다시 압축해 파일을 교체한다. 임시 기록은 플레이 중 추가 공간을 차지한다. 한 열은 최대 16 MiB, 한 묶음은 압축 전 열 데이터 합계 최대 64 MiB다.

호환 처리는 같은 JAR에 들어 있다. `PackedColumnStore`가 저장 형식을 담당하고 `PackedRegionFile`과 두 믹스인이 마인크래프트 및 C2ME의 읽기·쓰기 요청을 연결한다. [Linear의 영역 단위 압축](https://github.com/xymb-endcrystalme/LinearRegionFileFormatTools)과 [ChunkSqueeze의 별도 파일 및 내보내기](https://www.curseforge.com/minecraft/mc-mods/chunksqueeze)를 참고했다. 여기서는 한 열을 읽을 때 필요한 4×4 묶음만 푼다. 두 모드의 파일 형식을 읽는 기능은 없다.

기존 .mca 전용 도구에서 **열 정보만** 확인하려면 게임과 서버를 닫고 프로젝트 루트에서 아래처럼 실행한다. 새 폴더 또는 비어 있는 폴더를 월드 밖에 지정한다. 내보낸 각 열의 원본 데이터와 시각을 대조한다. 블록이 든 .bcl4는 변환하지 않으므로 이 결과만으로 바닐라에서 월드를 열 수 없다. 출력물을 원본 월드에 덮어쓰지 않는다.

```powershell
python -X utf8 -B compat/better-cubic-lod/tests/storage/export_mca.py "월드 경로" "내보낼 폴더"
```

새 월드에서 묶음 저장을 끄려면 JVM 옵션 `-Dbettercubiclod.pack=false`를 지정한다. 디스크 시험은 Java 21 환경에서 `python -X utf8 -B compat/better-cubic-lod/tests/storage/benchmark.py`로 실행한다. 기존 실험 월드의 복사본을 임시 폴더에서 사용한다.

## 6판 강 검사

실제 서버 검사는 프로젝트 루트의 `compat/better-cubic-lod/tests/river_v6/run.py`를 사용한다. 사용하지 않은 River6로 시작하는 검사 이름과 `--prepare --bcl-candidate <BCL 파일> --surface-repair <눈·조명 파일>`을 지정한다. 준비한 입력 목록을 확인한 뒤 같은 이름으로 `--execute`를 실행한다. 플레이어 월드의 시드와 배율을 사용하며 지형과 강 계산 결과는 새로 만든다.

이하 5판의 비교와 설치 기록은 당시 작업본과 검사 도구에 해당한다.

## 이 PC에서 재현하기

루트에서 `python -X utf8 -B compat/better-cubic-lod/assemble.py`를 실행한다. 이 스크립트는 설치된 TD와 Voxy, 현재 저장소의 1.21.1 개발 환경 및 `build/cubic-bench/bcc` 아래의 BCC를 확인한다. 5판의 실험용 JAR는 `build/cubic-bench/ready8`에 보관했다.

전용 서버 검사는 `tests/server/validation8b`와 `tests/server/adapter`의 내용을 해당 이름 그대로 `build/cubic-bench`에 준비한 뒤 저장소 루트에서 실행한다. 이전 비교의 기준 자료와 설치된 게임 구성이 필요하다. 진단용 서버는 한 번에 하나씩 실행한다. 새 검사마다 쓰지 않은 이름을 지정한다.

```powershell
python -X utf8 -B build/cubic-bench/validation8b/prepare.py TdBenchExample
python -X utf8 -B build/cubic-bench/validation8b/run.py TdBenchExample
python -X utf8 -B build/cubic-bench/validation8b/prepare.py BclBenchExample
python -X utf8 -B build/cubic-bench/validation8b/run.py BclBenchExample --bcc
python -X utf8 -B ../../compat/better-cubic-lod/tests/server/compare.py TdBenchExample BclBenchExample
python -X utf8 -B ../../compat/better-cubic-lod/tests/storage/inspect_packed.py TdBenchExample BclBenchExample
```

양쪽 run.py 명령에 `--surface`를 추가하면 별도의 지하 이동 및 구조물 요청 없이 종료한다. 측정 구간은 예열 16청크 다음 64청크다. 실험판에서는 지표 근처 396개 큐브가 완료될 때까지 기다린다. 게임에서의 프레임 속도나 모든 높이가 준비되는 시간과는 다르다. 이후 하강 검사는 서버에서 플레이어 이동과 같은 요청 함수에 속도를 입력하며 실제 낙하 중 충돌 판정까지 재현하지 않는다.

클라이언트 검사는 `tests/voxy`에서 별도로 수행한다. 고정 지점의 지표, 지하 이동 후 원래 청크가 해제된 상태, 게임 종료 후 저장된 Voxy 데이터를 구분해 기록한다. Voxy 저장 데이터 비교로 셰이더 렌더링까지 동일하다고 판정할 수 없다.
## 1.0.5 전용 서버 측정 기록

시드 `6625205117135903454`, 스케일 2, 지형 프로필 1, 새 청크와 빈 강 캐시에서 각각 두 번 실행했다. 모든 시험은 구조물 생성을 켜고 16청크를 예열한 다음 X 62~69, Z -76~-69의 64청크를 8개씩 요청했다. 지표 시험은 이후에 정제소와 탑을 따로 요청하지 않았다.

| 항목 | 기존 TD | 실험판 |
|---|---:|---:|
| 첫 측정 64청크 | 19.142초 | 18.700초 |
| 두 번째 측정 64청크 | 19.045초 | 19.659초 |
| 두 번 합산 처리량 | 3.35청크/초 | 3.34청크/초 |
| 예열을 포함한 80청크 평균 | 100.64초 | 104.93초 |
| 지표 시험에서 64청크만 모아 계산한 크기 | 520 KiB | 472 KiB |
| 지표 시험의 이웃 포함 지형 파일 | 7,753,728바이트 | 8,601,600바이트 |
| 지표 시험에서 저장한 청크 열 | 1,689개 | 1,953개 |

예열 직후 실험판의 측정 범위에는 이미 12개 청크 열이 열려 있었고 완료한 큐브는 0개였다. 기존 TD에서 완료한 청크도 0개였다. 실험판의 지표 396개 큐브와 기존 TD의 전체 높이를 각각 끝낼 때까지 측정했다. 두 번째 실험판 월드에 실제 저장된 측정 구간의 큐브는 미완성 이웃 구간을 포함해 939개다. 64청크만의 크기는 공통 머리말을 제외하고 선택한 묶음만 영역별로 다시 모은 값이다. 실제 지형 파일은 주변 청크 열과 머리말까지 모두 포함한다. Voxy DB와 엔티티 등은 이 용량에 포함하지 않는다.

- `TdBenchA`와 `BclBenchSlabA`에서 지표 측정 후 탑과 정제소를 추가 검사했다. 기존 구조물 두 개의 위치와 범위가 같고, 요청한 72개 큐브가 모두 준비됐다. 정제소 안쪽 수중 심층암 반블록은 기존 15개 위치가 일치하고 한 개가 더 생겼다. 수정 전 `BclBenchA`의 낙수 네 칸은 수정 후 없었다. 발광 이끼·광석·풀과 일부 조명은 다르다.
- 서버에서 Y 84의 보행 조건으로 3개 큐브를 추가해 Y 0까지 1.40초, 이어 빠른 낙하 조건으로 4개를 추가해 Y -64까지 1.10초가 걸렸다. 지표의 시험 블록은 그대로였다. `tests/underground/run.py`에서 Y -30~115에 걸친 합성 구조물과 이동 범위를 따로 검사한다.
- `TdBenchB`와 `BclBenchSlabB`는 별도 하강·구조물 요청을 생략했다. 새 실험판에서 포착한 두 번의 결과 모두 지표 16,384곳의 바이옴이 기준과 같았고 지면 높이 한 곳이 달랐다. 풀까지 포함한 최상단 블록의 종류와 위치는 일치하지 않았다.

클라이언트 확인에는 `tests/voxy/client.py --run v숫자 --prepare`로 새로운 시험 디렉터리를 준비한다. 실제 실행은 같은 명령에서 `--prepare`를 뺀다. 실험판은 두 명령에 모두 `--candidate 1.0.5`를 붙인다. 두 월드가 정상 종료한 뒤 각각 `read_far.py`에 실행 이름을 넘기고 `compare.py`에 두 이름을 기존 TD부터 차례로 전달한다.

## 1.0.5 클라이언트 결과

`voxy4/runs/v3`와 `voxy4/runs/v5`에서 같은 시드로 확인했다. 시작 위치 주변 9×9청크의 중앙 지점 81곳에서 높이와 지표 블록이 일치했다. 두 월드 모두 Voxy 근거리 블록·바이옴·조명이 각 월드의 실제 값과 81곳 전부 일치했다. 실험판은 새 월드 입장 시 주변 큐브 준비를 기다리는 기록이 300틱까지 남았다. 실제 착지 위치는 X 1536, Y 211, Z -1536이었다.

관전 모드로 Y 16에 이동했을 때 두 월드 모두 안산암을 받았다. 320블록 이동해 처음 81청크가 모두 해제된 다음에도 원본에서 블록이 있던 위치가 실험판에서 공기가 된 사례는 없었다. 가장 먼 단계에서 79곳은 같은 값이고 섬록암이 돌로, 공기가 잔디로 바뀐 곳이 각각 한 곳이었다. 절벽 6곳을 포함해 지표 아래 16블록과 32블록에서 양쪽 모두 81곳에 지형이 남았다. 두 월드 모두 Photon 대체 렌더링 경고가 있었다. Voxy 실시간 데이터와 종료 후 저장값을 검증한 범위다.

## 1.0.6 저장 시험

1.0.5의 `BclBenchSlabB` 복사본으로 64열의 939개 큐브를 같은 순서로 저장했다. 매번 저장소를 다시 열어 지표 396개를 읽고, 64열에서 잔디 블록을 각각 한 개씩 흙으로 바꾼 다음 나머지 큐브도 대조했다. 같은 4 MiB 메모리 설정으로 두 번 예열한 뒤 일곱 번의 중앙값을 구했다. 운영체제 파일 캐시는 유지했다.

| 압축 범위 | 큐브 파일 합계 | 최초 저장 | 지표 무작위 읽기 | 64곳 수정 저장 |
|---|---:|---:|---:|---:|
| 16×16×64 | 248 KiB | 133.14ms | 8.71ms | 28.86ms |
| 32×32×64 | 204 KiB | 134.99ms | 4.53ms | 24.62ms |
| 64×64×64 | 200 KiB | 132.72ms | 3.61ms | 26.28ms |

표에는 네 파일의 머리말을 포함하고 .mca는 제외했다. 메모리 재사용을 끄면 무작위 읽기는 차례로 18.70ms, 37.81ms, 85.18ms로 늘었다. 넓게 흩어진 큐브를 한 개씩 읽는 상황에서는 큰 묶음의 이득이 줄 수 있다.

새 서버 `BclBenchPack64A`는 높이 방향으로 최대 4개씩 생성했고, 예열 후 64열의 지표 큐브 396개를 19.19초에 완성했다. 이 64열에 미완성 543개를 포함해 총 939개가 저장됐다. 이웃을 포함하면 2,440개다. 저장된 2,440개와 비어 있는 13,944개 자리를 서버 JAR로 다시 읽고 대조했다. 전체 큐브 파일은 516 KiB에서 372 KiB로 줄고 열 정보 파일은 7,884 KiB로 같았다. 두 시험은 독립 생성했으므로 개별 식물·암석 등에는 차이가 있다. Voxy와 생성, 주변 로딩 클래스가 1.0.5와 같은지 빌드 파일로 확인했다. 이 버전에서는 Voxy 클라이언트를 재실행하지 않았다.

## 1.0.7 열 정보 저장 시험

시드와 구간, 모드 및 설정을 1.0.6의 `BclBenchPack64A`에 맞췄다. 시작 파일 1,183개에서 실험판 JAR만 바꿨다. 첫 시험 `BclBenchMcaA`는 전체 저장 직후 임시 기록이 남아 복사본 검사가 중단됐다. `BclBenchMcaB`에서는 전체 저장 직후 기록 4개를 확인했다. 오버월드의 쓰기 대기열을 비운 뒤에는 0개였고 파일 목록과 내용이 같은 복사본으로 검사했다. 복사한 64열을 게임의 저장 기능으로 읽고 스캔한 뒤 8개를 수정했다. 저장소를 닫고 다시 열어 수정한 8개와 나머지 56개를 전부 대조했다. 별도의 일반 .mca 경로에서도 1열을 저장한 뒤 다시 읽고 스캔했다.

| 기준 | 1.0.6 | 1.0.7 |
|---|---:|---:|
| 이동 구간 64열만 따로 압축한 지형 추정치 | 428 KiB | 195.4 KiB |
| 이웃 포함 열 정보 1,953개 | 7,884 KiB | 140.9 KiB |
| 이웃 포함 큐브 2,440개 | 372 KiB | 372 KiB |
| 이웃 포함 지형 파일 크기 합계 | 8,256 KiB | 512.9 KiB |
| 파일별로 4 KiB 단위로 올림한 합계 | 8,256 KiB | 532 KiB |

첫 행은 공용 파일 머리말과 이웃을 빼고 64열의 큐브 939개와 열 정보만 다시 계산했다. 기존 TD의 같은 구간은 520 KiB였다. 전체 지형 파일에는 예열 및 주변 미완성 청크가 포함된다. 각 파일의 실제 길이를 썼고 별도의 형식 표시 파일, 엔티티, POI, Voxy 등은 제외했다. 서버를 종료한 뒤의 결과이며 실행 중에는 임시 파일도 생긴다. 두 서버가 따로 지형을 생성했으므로 별도로 1.0.6의 원본 열 정보 1,953개를 고정해 검사했다. 이때 새 형식으로 144,129바이트를 사용했고 저장소를 다시 열었을 때 모든 열의 원본 데이터가 일치했다.

지표 396개 큐브 준비 시간은 각 성공 실행에서 19.19초와 22.61초였다. 한 번씩 측정한 값이고 전체 저장 및 재열기 시간은 제외했다. 저장 구조에 따른 속도 차이는 확정하지 않았다. 생성, 로딩, Voxy를 포함해 1.0.6 JAR에 있던 클래스들은 바이트 단위로 일치했다. 1.0.7에서 실제 클라이언트 재접속과 Voxy 렌더링은 검사하지 않았다.

저장 시험은 프로젝트 루트에서 다음과 같이 실행한다. Java 21 및 위에서 생성한 시험 월드가 필요하다.

```powershell
python -X utf8 -B compat/better-cubic-lod/tests/storage/run_columns.py --jdk "$env:APPDATA/PrismLauncher/java/java-runtime-delta" --world build/structure-density/BclBenchPack64A/world
python -X utf8 -B compat/better-cubic-lod/tests/storage/inspect_packed.py TdBenchB BclBenchPack64A BclBenchMcaB
python -X utf8 -B compat/better-cubic-lod/tests/storage/reopen.py --jdk "$env:APPDATA/PrismLauncher/java/java-runtime-delta" build/structure-density/BclBenchMcaB
python -X utf8 -B -m unittest discover -s compat/better-cubic-lod/tests/storage -p test_export_mca.py
```

## Voxy 저장 최적화

큐브 모드와 Voxy는 별도 JAR다. Voxy 0.2.12-alpha의 기존 월드 설정이 기본값 1이면 새로 쓰는 지형을 모든 거리에서 Zstd 9로 압축한다. 기존 해상도, 블록, 바이옴, 조명, 파일 형식은 유지한다. 월드에 지정한 1 이외의 압축 설정은 유지한다. JVM 옵션 `-Dvoxy.storage.compressionLevel=1`로 기존 압축 정책을 선택할 수 있다. 이때 가장 가까운 단계는 6이고 다른 단계는 1이다. 새 빌드에서는 종료 시 저장 대기 중인 변경 사항을 파일에 반영해 RocksDB가 오래된 기록을 정리할 수 있게 한다. 기존 월드 전체를 강제로 다시 쓰지 않는다.

기존 시험 월드 복사본을 구버전과 신버전으로 각각 다시 저장한 뒤 반대 버전으로 읽었다. 지형 2,607개와 번호표 638개가 모두 일치했다. 순수 지형 데이터는 큐브 월드에서 817,774 → 717,902바이트, 일반 TD 월드에서 2,434,345 → 2,183,099바이트로 줄었다. 같은 복사본 전체를 한 번 갱신하고 닫은 직후 두 저장 폴더의 감소율은 각각 약 5%였다. 기존 로그가 정리되는 효과는 월드마다 다르다.

큐브 월드의 순수 압축 연산은 약 51 → 102ms, 해제는 8.7 → 6.3ms였다. 각 거리 구간의 3회 중앙값 합계다. 월드 생성과 화면 표시 시간은 이 측정에서 제외했다. `tests/voxy/storage_costs.py`로 압축 단계를 비교하고 `tests/voxy/storage_reopen.py --baseline 이전JAR --candidate 새JAR --sha256 새JAR해시`로 다시 읽기를 확인한다.

기존 그래픽 수정이 포함된 Voxy 원본과 같은 상위 폴더의 Voxy 저장소가 필요하다. 아래 명령은 이 PC에서 설치하기 전 상태를 기준으로 한다. 이미 설치한 경우 원본 JAR는 `.terrain-diffusion-backups/cubic-1.0.7/previous/mods`에서 찾을 수 있다. 이전 비교를 재현하려면 원래 모드와 설정을 갖춘 별도 인스턴스를 사용한다.

```powershell
python -X utf8 -B compat/better-cubic-lod/assemble_voxy.py
python -X utf8 -B compat/better-cubic-lod/tests/voxy/client.py --run v6 --candidate 1.0.7 --voxy-jar build/cubic-bench/voxy-storage/voxy-0.2.12-alpha.jar
python -X utf8 -B compat/better-cubic-lod/tests/voxy/read_far.py v6
python -X utf8 -B compat/better-cubic-lod/install.py --validation build/structure-density/BclBenchMcaB/validation-evidence.json --client v6
```

재시험에는 아직 쓰지 않은 실행 이름을 사용한다. 마지막 명령은 검증만 한다. 설치하려면 마인크래프트를 종료하고 마지막 명령에 `--apply`를 추가한다. 설치 도구는 기존 TD와 추론 라이브러리의 일치 여부를 검사하고 Voxy, Better Cubic Chunks, Better Cubic LOD와 관련 설정만 변경한다.

실제 클라이언트 시험 `v6`에서 지표 81곳의 블록·바이옴·조명이 Voxy 데이터와 일치했다. Y 16에서 지하가 로딩됐고, 320블록 이동 후 기존 청크 81개가 모두 해제됐다. 가장 먼 단계에서 게임 실행 중 데이터와 종료 후 저장 데이터가 81곳 모두 일치했다. 이 중 69곳이 공기가 아닌 블록이었다. 종료 후 Voxy 폴더는 932,398바이트였고 쓰기 로그는 0바이트였다. 이전 v5에서 따로 생성한 지하 표본은 안산암, 이번에는 섬록암이었다. 기존 EMI·Vinery 연동 오류와 Photon 카메라 대체 경고도 남았다. 이 시험에서는 셰이더 화면 자체를 비교하지 않았다.
