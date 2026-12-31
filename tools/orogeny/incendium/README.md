# Incendium 5.4.4 원점 생성 비용을 줄이는 시험

Minecraft 1.21.1 NeoForge에서 검증한 선택 도구다. 새 월드에서 상시 도우미용 강제 로드를 만들지 않는다. 기존 월드에 남아 있는 강제 로드는 건드리지 않는다. 다른 버전은 입력 해시를 검사할 때 중단한다. 원본과 개조한 JAR 모두 직접 배포하지 않는다.

저장소 루트에서 다음 명령으로 새 사본만 만든다. 기존 파일은 덮어쓰지 않는다.

```powershell
python -X utf8 -B tools/orogeny/incendium/patch_incendium.py --jar "원본 Incendium JAR 경로" --out build/incendium-test/Incendium_1.21.x_v5.4.4.jar
```

시험 월드에서 원본과 새 사본을 함께 로드하면 안 된다. 기존 강제 로드를 정리하는 `td_incendium:migrate` 함수는 자동으로 호출되지 않는다. 원점의 강제 로드는 소유자 정보가 없다. 관리자나 다른 모드도 원점을 사용하면 해제하면 안 된다.

## 동작 대조

`functional.java.in`은 전용 시험 월드에서 지표와 전 높이 측정을 마친 다음 저장 직전에 넣은 River6Probe 작업 스레드용 코드다. 시험 엔티티를 소환하고 난수 상태를 바꾸므로 플레이 월드에서 실행하지 않는다. 원본은 그대로, 개조본은 `/* EXPECT_CANDIDATE */ false` 한 곳만 true로 바꿔 실행했다. 두 실행의 정상 종료와 검증 기록을 먼저 확인한다.

```powershell
python -X utf8 -B tools/orogeny/incendium/compare.py "원본 시험의 river6-cubic.json" "개조 시험의 river6-cubic.json"
```

명령 결과는 수치로 비교한다. 실제 투구 입자의 모양이나 모든 보스 전투 상황을 검증하는 도구는 아니다. 측정 범위와 결과는 [4차 기록](../channel-v6/ENGINE_V4.md)에 있다.
