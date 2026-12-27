# 같은 물길에서 배율별 강폭 비교

완료된 전용 서버 시험의 원본 고도와 강수 가중치로 같은 물길을 다시 계산한다. 게임과 모델을 실행하지 않는다. 기준은 `build/structure-density/tdsurf-dec25-v3wide6`의 긴 강 191장과 `tdsurf-dec25-v3final`의 대조 구간 173장이다. 각 폴더의 `world/surface-fresh.json`과 `world/data/terrain_diffusion_surface_rivers/`만 읽는다.

버전 10은 임시 복사본에서만 프로필 3으로 바꾸고, 버전 3 당시의 고도와 강수량에 현재 강과 호수 계산을 적용한다. `lakeCenters`는 중심선에서 호수에 해당하는 칸 수다. 이 칸은 물살이 없으므로 흐름 오류 집계에서 제외한다. 실제 프로필 3 월드에서 생성한 블록은 상위 폴더의 전용 서버 검사로 확인한다.

## 실행

저장해 둔 기존 소스와 현재 소스를 비교하려면 새 결과 폴더 이름을 정한다. `--source`는 `HeightConverter.java`와 `river/`가 있는 폴더를 가리킨다. 생략하면 현재 작업 중인 `world/`를 쓴다. JDK 21과 로컬 Gradle 저장소의 Gson 2.10.1이 필요하다.

```powershell
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 3 --source build/surface-v3-width-review/baseline-source --out build/surface-v3-width-review/old
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 4 --out build/surface-v3-width-review/final
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 5 --fixture v3final --scale 1 --out build/surface-width-v5
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 6 --fixture v3final --scale 1 --out build/surface-width-v6
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 7 --fixture v3final --scale 1 --out build/surface-width-v7
python -X utf8 -B tools/river_planner/surface/width/measure.py --version 10 --fixture v3final --scale 1 --out build/surface-width-v10
```

`--java-home`으로 JDK 폴더를 지정할 수 있다. `--fixture v3wide6 --scale 6`이면 긴 강 6배만 확인한다. 버전 5부터 `SurfaceRiverMorphology.java`, 버전 6부터 `SurfaceRiverShore.java`, 버전 7부터 `SurfaceRiverChannel.java`가 필요하다. 이전 버전은 각 버전에 맞는 저장 소스로도 실행할 수 있다. 임시 복사본의 머리글에서 버전과 배율만 바꾼다. 게임 전역 설정은 저장 해상도 30과 배율 1~6에 맞춰 고정한다. 원본 지형이 빠져 있으면 계산을 멈춘다.

## 읽는 법

- `summary.json`에 조건과 소스 지문, `*-sections.csv`에 폭을 잰 단면, `*-centers.csv`에 중심선의 수면·수심·물살을 남긴다. v3 원래 배율에서는 저장된 전체 계획과 보고서에 있는 강바닥, 수면, 물살까지 일치해야 완료된다.
- 기존 `verify_saved.longest_reach`로 선택한 긴 강 101개 선분과 대조 구간 34개 선분을 고정한다. `longest`는 각 버전에서 별도로 찾은 최장 경로다. 나머지 수치는 원래 고정한 경로에서 잰다.
- 1배 기준 한 블록을 지날 때마다 중심선에 직각인 선을 양쪽으로 뻗는다. 통과하는 물 블록의 길이를 더하고 첫 마른 칸에서 멈춘다. `planned`는 계획 반폭의 두 배다. `total`은 물이 이어지는 전체 폭으로, 지류와 버전 5 이후의 물가 굴곡도 포함한다. `main`은 이 중 본류 선분의 기본 폭으로 계산해도 물이 있는 범위다. 본류와 지류가 겹치면 본류에 포함한다.
- 조사 경계를 넘거나 한쪽으로 128블록을 넘겨 아직 물이 이어지면 해당 폭을 잘린 값으로 표시하고 폭 통계에서 제외한다. 대조 구간의 마지막 지점이 조사 경계에 걸린다. `lastComplete`는 끝에서 가장 가까운 온전한 단면이다.
- `32`와 `64`는 각각 월드 배율에 32와 64를 곱한 거리다. 폭 증가량은 도착 폭에서 출발 폭을 뺀 값이다. 마지막 짧은 간격은 증가량에서 제외한다. `p95`는 오름차순으로 정렬하고 전체 수의 95%를 올림한 순위의 값이다. `thirds`는 길이를 셋으로 나눈 구간별 평균이다.
- 중심선을 반 블록 이하 간격으로 따라가며 좌표를 반올림하고 연달아 겹친 칸을 뺀다. 대각선은 옆면으로 이어지는 중간 물 블록도 확인한다. 선택한 버전의 물살 계산을 쓰며, 물살의 크기는 게임에 기록할 수평 벡터와 같은 단위다. 새 계산 결과는 블록을 배치하고 틱이 지난 뒤의 상태까지 보장하지 않는다.
