# 주민 모험 지도와 큐브 지표 패치

마인크래프트 1.21.1의 NeoForge 인스턴스용이다. 기존 TD와 큐브 저장 모드는 그대로 둔다. 두 JAR는 별개로 작동한다.

- **Supplementaries Async Maps**는 Visible Traders가 주민 거래를 미리 만들 때도 모험 지도 탐색을 예약하고 바로 틱을 끝낸다. 청크가 준비되면 실제 구조물이 있는지 확인한다. 지도 미리보기는 별도 작업으로 계산한다. 찾는 동안은 해당 거래만 잠기며, 지도 제작과 판매 목록 갱신은 서버가 처리한다.
- **TD Cubic Surface Repair**는 하늘빛 정보가 생략된 큐브에 서버의 빛 값을 보내고, 화면에 빛을 반영한 뒤 주변을 다시 그린다. 새 지표에서는 눈을 놓을 수 있는 위치를 다시 확인한다. 기존 월드는 제보한 청크 (417, -139)의 시드와 표면 기록이 일치할 때만 한 번 복구한다. 기존 지역의 눈을 전부 덮어쓰지 않는다.

탐색은 한 번에 하나씩 진행한다. 멀리 있는 구조물은 찾는 데 오래 걸릴 수 있다. 준비 중인 주민이 사라지면 해당 작업을 취소한다. 주민을 다시 불러오면 보관된 거래 조건으로 목적지를 다시 뽑을 수 있다. 미리보기는 지형 생성기의 바이옴을 써서 플레이어가 명령어로 바꾼 바이옴과 다를 수 있다.

## 이 PC에서 확인하기

프로젝트 루트에서 실행한다. 기존 NeoForge 개발용 파일과 설치된 모드를 사용한다. 게임을 닫고 원본 월드가 저장을 마친 상태에서 복사한다. 진단용 모드는 복사본에서만 사용한다.

```powershell
$env:JAVA_HOME = "$env:APPDATA\PrismLauncher\java\java-runtime-delta"
$env:GRADLE_USER_HOME = Join-Path (Split-Path -Parent (git rev-parse --path-format=absolute --git-common-dir)) ".gradle"
$mods = "$env:APPDATA\PrismLauncher\instances\1.21.1 neoforge rpg\minecraft\mods"
$project = "compat/supplementaries-async-maps"
$surface = "compat/better-cubic-lod/surface-repair"
.\gradlew.bat --offline --no-daemon --max-workers=4 -p $project jar
python -X utf8 -B "$project/tests/installed_api.py" --mods $mods --java-home $env:JAVA_HOME
python -X utf8 -B "$surface/assemble.py"
$map = "$project/build/libs/supplementaries-async-maps-neoforge-1.21.1-1.0.0.jar"
$light = "$surface/build/libs/td-cubic-surface-repair-1.0.1.jar"
$run = "map-light-" + (Get-Date -Format yyyyMMdd-HHmmss)
python -X utf8 -B "$project/integration/run.py" --name $run --jar $map --light-jar $light --world "새로운 세계 (10)"
```

실제 모드 조합으로 내장 서버를 실행한다. 시험에서는 주민이 청크 (325, -104)에 저장된 난파선을 찾도록 목적지 종류를 제한한다. 대기 중 구매와 중복 요청을 거부하는지, 틱이 진행되는지, 실제 지도와 원래 가격이 돌아오는지 확인한다. 그 다음 사진의 두 위치에서 지표와 지하의 하늘빛, 눈, 식물을 측정한다. 화면이 안정된 뒤 Voxy의 반블록 모델과 인접 블록을 기록한다. 이 검사는 모든 목적지나 새로 만드는 모든 지형을 검사하지 않는다.

실행이 정상 종료된 뒤 `build/structure-density/<실행명>`의 `trade-receipt.json`, 사진, 로그, `validation-evidence.json`을 확인한다. 아래 명령은 설치 전 확인만 한다. 통과한 두 파일을 추가하려면 같은 명령에 `--apply`를 붙인다. 처음 설치할 때는 기존 모드와 설정을 바꾸지 않는다.

```powershell
python -X utf8 -B "$project/integration/install.py" --validation "build/structure-density/$run/validation-evidence.json" --jar $map --light-jar $light
```
