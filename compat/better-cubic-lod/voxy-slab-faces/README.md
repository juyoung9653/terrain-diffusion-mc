# Voxy 반블록 경계 검사

이 PC의 Voxy 0.2.12-alpha에 적용된 큐브 저장 기능을 유지한다. 렌더링 구역의 첫 줄과 마지막 줄에서도 반블록의 면이 이웃 블록에 닿는지 확인한다. 하단 반블록 위 또는 상단 반블록 아래에 반 칸의 공간이 남으면 그 면을 그린다.

## 빌드와 비교

프로젝트 루트에서 실행한다. 설치 전에는 현재 Voxy가 입력이다. 설치 후 같은 검사를 반복하려면 아래 빌드 명령에 `--base "$env:APPDATA\PrismLauncher\instances\1.21.1 neoforge rpg\minecraft\.terrain-diffusion-backups\voxy-slab-faces\voxy-0.2.12-alpha.jar"`를 추가한다.

```powershell
$module = "compat/better-cubic-lod"
$jar = "$module/build/voxy-slab-faces/voxy-0.2.12-alpha.jar"
python -X utf8 -B "$module/voxy-slab-faces/build.py"
```

이전 검사에서 게임이 만든 잔디 블록, 하단 잔디 반블록, 상단 흙 반블록 모델 값을 쓴다. 같은 144가지 배치에서 원본은 4개 면이 빠지고 수정본은 누락이 없어야 한다. 빌드한 파일과 변경된 항목의 기록은 `voxy-build.json`에 남는다.

## 게임에서 확인하고 설치하기

기존 게임을 종료한 상태에서 실행한다. 복사한 월드와 기존 모드 조합을 사용한다. 시험용 모드는 원본 인스턴스에 설치하지 않는다.

```powershell
$run = "voxy-slab-" + (Get-Date -Format yyyyMMdd-HHmmss)
$evidence = "build/structure-density/$run/validation-evidence.json"
python -X utf8 -B "$module/tests/voxy/slab_integration/run.py" --name $run --jar $jar --world "새로운 세계 (10)"
python -X utf8 -B "$module/install_voxy.py" --validation $evidence --jar $jar
```

게임에서 불러온 모델로 시험용 블록 배치의 면을 검사한다. 바이옴 색은 실제 월드에 저장된 블록과 바이옴, 축소 단계에서 선택된 블록과 바이옴, 그래픽카드의 색상표를 따로 확인한다. 바이옴 경계의 색 섞기, 거리별 대표 블록 선택, 안개와 조명이 최종 화면의 색에 영향을 준다.

게임 종료 결과와 두 로그, `slab-receipt.json`의 수치를 확인한다. 마지막 명령은 설치 전 검사만 한다. 검사가 끝나면 같은 명령에 `--apply`를 추가해 설치한다. 교체 전 Voxy와 설치 기록은 인스턴스의 `.terrain-diffusion-backups/voxy-slab-faces`에 둔다.
