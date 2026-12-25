# Memory optimization validation

## 반복 측정

`launch.py run`과 `suite.py`는 기본으로 같은 입력의 성공 기록을 찾습니다.
게임을 열기 전에 실제 모드, 설정, 프로브, 선택한 팩, 실행 환경과 측정 순서를 확인합니다.
처음 확인한 기록은 실행 전후 입력이 같고 원본 프레임·실행 기록 검사를 통과해야 재사용합니다.
원본의 `benchmark-evidence.json`이 없는 구형 측정은 자동으로 재사용하지 않습니다.

```powershell
python -X utf8 -B tools/optimization_bench/launch.py run trial --plan
python -X utf8 -B tools/optimization_bench/suite.py --prefix trial --variants baseline no-badopt --repeats 2 --offline-only
```

`--plan`은 파일을 쓰지 않고 재사용 가능 여부와 누락된 입력을 보여 줍니다.
`--offline-only`는 게임을 열지 않습니다. `--force`는 저장된 결과를 건너뛰고 새 폴더에서 측정합니다.
환경변수 `MC_TEST_PLAN`, `MC_TEST_OFFLINE_ONLY`, `MC_TEST_FORCE`도 각각 1로 켤 수 있습니다.
같은 후보를 중복 입력하면 한 번만 포함합니다. 반복 번호와 순서는 별도 시험으로 구분합니다.
모든 후보의 사전 검사가 끝나야 첫 게임을 시작합니다. 집계 방식만 바뀌면 원본 기록으로 다시 계산합니다.
집계에서 `requested`는 요청한 이름이고 `run`은 실제로 측정한 원본 폴더입니다.

## Memory plan

`memory_plan.py snapshot-baseline` copies only the currently installed Terrain Diffusion JAR and records hashes of the relevant settings. It does not start Minecraft. After the release JAR is built, `memory_plan.py plan --optimized <jar>` writes a serial A/B launch plan.

The launcher supports only explicit collector and heap profiles. `--replace-mod` swaps an exact JAR only inside a new isolated run. `--config-line` changes a property only inside that clone. It never edits Prism's live instance.

Run the baseline and optimized ZGC pair first. The G1 and ModernFix dynamic-resource commands are conditional, separate experiments. The existing probe is a fixed render scene; use the terrain/Streams integration suite plus a live heap capture for terrain-generation retention.
